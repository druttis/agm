package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.AsmControlFlow;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

/** Destination-first virtual x87 operations. Each entry starts with an empty FPU stack. */
public final class AsmX87Planner {
    private static final List<AsmRegister> ST = List.of(ST0, ST1, ST2, ST3, ST4, ST5, ST6, ST7);
    private final List<AsmInstructionNode> nodes = new ArrayList<>();
    private final List<Set<AsmVirtualRegister>> live = new ArrayList<>();
    private final List<AsmVirtualRegister> stack = new ArrayList<>();
    private final List<AsmSymbol> symbols = new ArrayList<>();
    private final Set<String> names = new HashSet<>();
    private final List<AsmNode> output = new ArrayList<>();
    private int serial;

    private AsmX87Planner() {}

    public static AsmProgramNode lower(final AsmProgramNode program) {
        return new AsmX87Planner().plan(program);
    }

    private static boolean virtual(final AsmOperand operand) {
        return operand instanceof AsmVirtualRegister v && v.family() == AsmRegisterFamily.X87;
    }

    private static boolean pseudo(final AsmInstructionNode node) {
        return node.operands().stream().anyMatch(AsmX87Planner::virtual);
    }

    private static AsmVirtualRegister value(final AsmOperand operand) {
        if (!virtual(operand))
            throw new IllegalArgumentException("Expected virtual x87 value");
        return (AsmVirtualRegister) operand;
    }

    private static boolean store(final AsmOpcode op) {
        return op == FST || op == FSTP || op == FISTP;
    }

    private static void check(final AsmInstructionNode node) {
        final var args = node.operands();
        final int count = switch (node.opcode()) {
            case FLD1, FLDZ, FLDPI, FLDL2E, FLDLN2 -> 1;
            case FLD, FILD, FST, FSTP, FISTP, FABS, FCHS, FSQRT, FSIN, FCOS, FRNDINT, F2XM1 -> 2;
            case FADD, FSUB, FMUL, FDIV -> 3;
            default -> throw new IllegalArgumentException("Unsupported virtual operation " + node.opcode());
        };
        if (args.size() != count)
            throw new IllegalArgumentException("Invalid virtual arity for " + node.opcode());
        for (int j = 0; j < count; j++) {
            if (store(node.opcode()) && j == 0 || (node.opcode() == FLD || node.opcode() == FILD) && j == 1) {
                if (!(args.get(j) instanceof AsmMemory))
                    throw new IllegalArgumentException("Expected memory operand");
            } else {
                value(args.get(j));
            }
        }
    }

    private AsmProgramNode plan(final AsmProgramNode program) {
        final var probe = new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode n, final Void context) {
                nodes.add(n);
                if (pseudo(n))
                    check(n);
                if (n.operands().stream().noneMatch(AsmVirtualRegister.class::isInstance))
                    return n;
                return n.opcode() == JMP || n.opcode() == CALL ? n : new AsmInstructionNode(NOP);
            }
        }.visitProgramNode(program, null);
        if (nodes.stream().noneMatch(AsmX87Planner::pseudo))
            return program;
        if (!program.target().supports(AsmFeature.X87))
            throw new IllegalArgumentException("X87 is disabled");
        for (final var n : nodes)
            for (final var operand : n.operands())
                if (operand instanceof AsmVirtualRegister v && v.family() == AsmRegisterFamily.MMX
                        || operand instanceof AsmRegister r && r.family() == AsmRegisterFamily.MMX)
                    throw new IllegalArgumentException("MMX aliases the virtual x87 stack");
        symbols.addAll(program.symbols().symbols().values());
        names.addAll(program.symbols().symbols().keySet());
        final var graph = AsmControlFlow.build(probe);
        if (graph.layoutSensitive())
            throw new IllegalArgumentException("Cannot schedule around layout-sensitive code");
        for (final var site : graph.sites()) {
            final var e = site.effects();
            if (e.fpuState() == AsmEffects.FpuState.X87 || e.fpuState() == AsmEffects.FpuState.MMX
                    || e.fpuState() == AsmEffects.FpuState.EMPTY_TAGS || e.flow() == AsmEffects.Flow.CALL
                    || site.unknownExit() && e.flow() != AsmEffects.Flow.NEXT)
                throw new IllegalArgumentException("Virtual x87 requires closed control flow without calls or raw FPU state");
            live.add(Set.of());
        }
        liveness(graph);
        final var fragments = new ArrayList<AsmNode>();
        for (final var block : graph.blocks()) {
            stack.clear();
            stack.addAll(order(live.get(block.first())));
            for (int i = block.first(); i < block.endExclusive(); i++) {
                output.clear();
                final var site = graph.sites().get(i);
                final var node = nodes.get(i);
                if (site.effects().flow() == AsmEffects.Flow.BRANCH) {
                    branch(i, site.target(), node);
                } else {
                    final var next = site.successors().isEmpty() ? Set.<AsmVirtualRegister>of()
                            : live.get(site.successors().getFirst());
                    if (pseudo(node))
                        operation(node, next);
                    if (i + 1 == block.endExclusive())
                        balance(next);
                    if (!pseudo(node))
                        output.add(node);
                }
                fragments.add(output.size() == 1 ? output.getFirst() : new AsmBlockNode(output));
            }
        }
        final var result = new AsmRewriterVisitor<Void>() {
            private int index;
            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode node, final Void context) {
                return fragments.get(index++);
            }
        }.visitProgramNode(program, null);
        final var table = new AsmSymbolTable(symbols, List.copyOf(program.symbols().exports().values()), program.symbols().constants());
        final var lowered = new AsmProgramNode(program.target(), table, result.sections());
        if (nodes.stream().flatMap(n -> n.operands().stream()).noneMatch(o -> o instanceof AsmVirtualRegister && !virtual(o)))
            AsmControlFlow.build(lowered);
        return lowered;
    }

    private void liveness(final AsmControlFlow graph) {
        boolean changed;
        do {
            changed = false;
            for (int i = nodes.size() - 1; i >= 0; i--) {
                final var in = new HashSet<AsmVirtualRegister>();
                for (final int next : graph.sites().get(i).successors())
                    in.addAll(live.get(next));
                final var n = nodes.get(i);
                if (pseudo(n)) {
                    if (!store(n.opcode()))
                        in.remove(value(n.operands().getFirst()));
                    for (int j = 1; j < n.operands().size(); j++)
                        if (virtual(n.operands().get(j)))
                            in.add(value(n.operands().get(j)));
                }
                if (in.size() > 8)
                    throw new IllegalStateException("More than eight live x87 values");
                if (!in.equals(live.set(i, Set.copyOf(in))))
                    changed = true;
            }
        } while (changed);
        for (final int entry : graph.entries())
            if (!live.get(entry).isEmpty())
                throw new IllegalArgumentException("Uninitialized x87 value at instruction " + entry);
    }

    private static List<AsmVirtualRegister> order(final Set<AsmVirtualRegister> values) {
        return values.stream().sorted(Comparator.comparingInt(AsmVirtualRegister::id)).toList();
    }

    private void emit(final AsmOpcode op, final AsmOperand... operands) {
        output.add(new AsmInstructionNode(op, operands));
    }

    private void swap(final int index) {
        if (index != 0) {
            emit(FXCH, ST.get(index));
            Collections.swap(stack, 0, index);
        }
    }

    private void drop(final int index) {
        emit(FSTP, ST.get(index));
        stack.set(index, stack.getFirst());
        stack.removeFirst();
    }

    private void balance(final Set<AsmVirtualRegister> wanted) {
        for (int j = stack.size() - 1; j >= 0; j--)
            if (!wanted.contains(stack.get(j))) {
                drop(j);
                j = stack.size();
            }
        final var sorted = order(wanted);
        for (int j = sorted.size() - 1; j > 0; j--)
            if (!stack.get(j).equals(sorted.get(j))) {
                swap(stack.indexOf(sorted.get(j)));
                swap(j);
            }
        if (!stack.equals(sorted))
            throw new IllegalStateException("Unbalanced x87 edge");
    }

    private AsmSymbol label() {
        String name;
        do {
            name = "_agm_x87_" + serial++;
        } while (!names.add(name));
        final var symbol = new AsmSymbol(name, AsmBinding.LOCAL);
        symbols.add(symbol);
        return symbol;
    }

    private void branch(final int i, final int target, final AsmInstructionNode node) {
        final var taken = live.get(target);
        final var fall = live.get(i + 1);
        if (taken.containsAll(fall)) {
            balance(taken);
            output.add(node);
            balance(fall);
            return;
        }
        final var saved = List.copyOf(stack);
        final var edge = label();
        final var resume = label();
        emit(node.opcode(), new AsmSymbolReference(edge));
        balance(fall);
        emit(JMP, new AsmSymbolReference(resume));
        output.add(new AsmLabelNode(edge));
        stack.clear();
        stack.addAll(saved);
        balance(taken);
        emit(JMP, node.operands().getFirst());
        output.add(new AsmLabelNode(resume));
    }

    private void room() {
        if (stack.size() >= 8)
            throw new IllegalStateException("No free x87 stack slot; implicit rounding spill refused");
    }

    private void operation(final AsmInstructionNode node, final Set<AsmVirtualRegister> next) {
        final var op = node.opcode();
        final var args = node.operands();
        if (store(op)) {
            final var source = value(args.getLast());
            final var memory = (AsmMemory) args.getFirst();
            swap(stack.indexOf(source));
            if (!next.contains(source)) {
                emit(op == FISTP ? FISTP : FSTP, memory);
                stack.removeFirst();
            } else if (op == FISTP || memory.size() == AsmOperandSize.TWORD) {
                room();
                emit(FLD, ST0);
                emit(op == FISTP ? FISTP : FSTP, memory);
            } else {
                emit(FST, memory);
            }
            return;
        }
        final var dst = value(args.getFirst());
        final var keep = new HashSet<>(next);
        keep.remove(dst);
        if (args.size() == 1 || args.getLast() instanceof AsmMemory) {
            room();
            if (args.size() == 1)
                emit(op);
            else
                emit(op, args.getLast());
            stack.addFirst(dst);
        } else {
            final var a = value(args.get(1));
            final var b = value(args.getLast());
            final boolean reverse = !a.equals(b) && (keep.contains(a) && !keep.contains(b)
                    || !keep.contains(a) && !keep.contains(b) && stack.getFirst().equals(b));
            final var first = reverse ? b : a;
            final var second = reverse ? a : b;
            final boolean duplicate = keep.contains(first);
            if (duplicate) {
                room();
                emit(FLD, ST.get(stack.indexOf(first)));
                stack.addFirst(first);
            } else {
                swap(stack.indexOf(first));
            }
            if (args.size() == 2) {
                emit(op);
            } else if (!a.equals(b) && !keep.contains(a) && !keep.contains(b) && stack.indexOf(second) == 1) {
                final var pop = switch (op) {
                    case FADD -> FADDP;
                    case FMUL -> FMULP;
                    case FSUB -> reverse ? FSUBP : FSUBRP;
                    case FDIV -> reverse ? FDIVP : FDIVRP;
                    default -> throw new AssertionError(op);
                };
                emit(pop, ST1, ST0);
                stack.removeFirst();
            } else {
                final var arithmetic = reverse && op == FSUB ? FSUBR : reverse && op == FDIV ? FDIVR : op;
                final int index = duplicate && first.equals(second) ? 1 : stack.indexOf(second);
                emit(arithmetic, ST0, ST.get(index));
            }
            stack.set(0, dst);
        }
        // The result is ST0. Remove dead inputs without narrowing any live value.
        if (stack.lastIndexOf(dst) > 0)
            drop(stack.lastIndexOf(dst));
        for (int j = stack.size() - 1; j >= 0; j--) {
            if (!next.contains(stack.get(j))) {
                drop(j);
                j = stack.size();
            }
        }
    }
}

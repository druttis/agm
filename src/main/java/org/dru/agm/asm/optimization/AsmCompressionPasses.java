package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;
import java.util.function.UnaryOperator;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

/** Generate hypotheses only. Every result must pass the original module check. */
final class AsmCompressionPasses {
    private AsmCompressionPasses() {}

    static List<AsmOptimizer.Pass> passes(final AsmProgramNode p) {
        final var passes = new ArrayList<AsmOptimizer.Pass>();
        passes.add(new AsmOptimizer.Pass("forms", program -> instructions(program, n -> {
            final var ops = n.operands();
            if ((n.opcode() == OR || n.opcode() == TEST) && ops.getFirst() instanceof AsmRegister
                    && ops.getFirst() == ops.getLast())
                return new AsmInstructionNode(n.opcode() == OR ? TEST : OR, ops);
            return n;
        })));
        passes.add(new AsmOptimizer.Pass("constants", program -> lists(program, AsmCompressionPasses::reuse)));
        passes.add(new AsmOptimizer.Pass("ones", program -> instructions(program, n -> {
            if (n.opcode() == MOV && n.operands().getFirst() instanceof AsmRegister dst
                    && n.operands().getLast() instanceof AsmImmediate value && value.value() == -1)
                return new AsmInstructionNode(OR, dst, value);
            return n;
        })));
        passes.add(new AsmOptimizer.Pass("repeat", AsmCompressionPasses::repeat));
        passes.add(new AsmOptimizer.Pass("cluster", program -> lists(program, AsmCompressionPasses::cluster)));
        for (final var order : Order.values())
            passes.add(new AsmOptimizer.Pass("order-" + order.name().toLowerCase(Locale.ROOT),
                    program -> lists(program, nodes -> reorder(nodes, order))));
        final var registers = switch (p.target().mode()) {
            case BITS16 -> List.of(AX, BX, CX, DX, SI, DI);
            case BITS32 -> List.of(EAX, EBX, ECX, EDX, ESI, EDI);
            case BITS64 -> List.of(RAX, RBX, RCX, RDX, RSI, RDI);
        };
        for (final var a : registers)
            for (final var b : registers) {
                if (a.index() >= b.index()) continue;
                passes.add(new AsmOptimizer.Pass("swap-" + a + "-" + b, program -> instructions(program,
                        n -> new AsmInstructionNode(n.opcode(), n.operands().stream()
                                .map(op -> exchange(op, a, b)).toList(), n.encoding()))));
            }
        return passes;
    }

    private enum Order { VALUE, REGISTER }

    // Sort only independent literal loads. A partial write aliases its whole register family.
    private static List<AsmNode> reorder(final List<AsmNode> nodes, final Order order) {
        final var result = new ArrayList<>(nodes);
        for (int start = 0; start < nodes.size();) {
            final var run = new ArrayList<AsmInstructionNode>();
            final var indices = new HashSet<Integer>();
            int end = start;
            while (end < nodes.size() && nodes.get(end) instanceof AsmInstructionNode n
                    && n.opcode() == MOV && n.operands().getFirst() instanceof AsmRegister dst
                    && n.operands().getLast() instanceof AsmImmediate && indices.add(dst.index())) {
                run.add(n);
                end++;
            }
            if (run.size() > 1) {
                run.sort(order == Order.VALUE
                        ? Comparator.comparingLong(n -> ((AsmImmediate) n.operands().getLast()).value())
                        : Comparator.comparingInt(n -> ((AsmRegister) n.operands().getFirst()).index()));
                Collections.copy(result.subList(start, end), run);
            }
            start = Math.max(start + 1, end);
        }
        return result;
    }

    private static AsmRegister swap(final AsmRegister r, final AsmRegister a, final AsmRegister b) {
        return r == a ? b : r == b ? a : r;
    }

    private static AsmOperand exchange(final AsmOperand operand, final AsmRegister a, final AsmRegister b) {
        return switch (operand) {
            case AsmRegister r -> swap(r, a, b);
            case AsmMemory m -> new AsmMemory(m.size(), m.addressSize(), swap(m.base(), a, b),
                    swap(m.index(), a, b), m.scale(), m.displacement(), m.symbol(), m.subtract(), m.disp8(),
                    m.disp32(), m.splitDisplacement());
            default -> operand;
        };
    }

    private static AsmProgramNode instructions(final AsmProgramNode p, final UnaryOperator<AsmInstructionNode> op) {
        return new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode n, final Void context) {
                final var result = op.apply(n);
                return result.opcode() == n.opcode() && result.operands().equals(n.operands()) ? n : result;
            }
        }.visitProgramNode(p, null);
    }

    private static AsmProgramNode lists(final AsmProgramNode p, final UnaryOperator<List<AsmNode>> op) {
        return new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitBlockNode(final AsmBlockNode n, final Void context) {
                return n.withChildren(op.apply(n.children()));
            }

            @Override
            public AsmNode visitSectionNode(final AsmSectionNode n, final Void context) {
                if (!n.section().flags().contains(AsmSectionFlag.EXECUTE)) return n;
                final var section = (AsmSectionNode) super.visitSectionNode(n, context);
                return section.withChildren(op.apply(section.children()));
            }
        }.visitProgramNode(p, null);
    }

    private static List<AsmNode> reuse(final List<AsmNode> nodes) {
        final var result = new ArrayList<>(nodes);
        for (int i = 1; i < nodes.size(); i++) {
            if (nodes.get(i - 1) instanceof AsmInstructionNode prev && prev.opcode() == MOV
                    && prev.operands().getFirst() instanceof AsmRegister src
                    && prev.operands().getLast() instanceof AsmImmediate value
                    && nodes.get(i) instanceof AsmInstructionNode next && next.opcode() == MOV
                    && next.operands().getFirst() instanceof AsmRegister dst && dst != src
                    && dst.size() == src.size() && value.equals(next.operands().getLast()))
                result.set(i, new AsmInstructionNode(MOV, dst, src));
        }
        return result;
    }

    private static AsmProgramNode repeat(final AsmProgramNode p) {
        final var leaves = new HashMap<AsmSymbol, List<AsmNode>>();
        for (final var section : p.sections())
            for (final var node : section.children())
                if (node instanceof AsmFunctionNode fn) {
                    final var body = fn.body().children();
                    if (!body.isEmpty() && body.size() <= 16 && body.stream().allMatch(AsmInstructionNode.class::isInstance)
                            && body.getLast() instanceof AsmInstructionNode last && last.opcode() == RET)
                        leaves.put(fn.symbol(), body);
                }
        return lists(p, nodes -> {
            if (nodes.isEmpty() || !(nodes.getLast() instanceof AsmInstructionNode jump) || jump.opcode() != JMP
                    || !(jump.operands().getFirst() instanceof AsmSymbolReference ref) || ref.addend() != 0
                    || !leaves.containsKey(ref.symbol())) return nodes;
            final var result = new ArrayList<>(nodes.subList(0, nodes.size() - 1));
            result.addAll(leaves.get(ref.symbol()));
            return result;
        });
    }

    private static boolean closed(final List<AsmNode> nodes) {
        return !nodes.isEmpty() && nodes.getLast() instanceof AsmInstructionNode last
                && (last.opcode() == RET || last.opcode() == JMP);
    }

    private static String signature(final List<AsmNode> nodes) {
        final var key = new StringBuilder();
        for (final var node : nodes)
            if (node instanceof AsmInstructionNode n) key.append(n.opcode()).append(n.operands());
        return key.toString();
    }

    // Only move whole units without fall-through. Keep the physical entry fixed.
    private static List<AsmNode> cluster(final List<AsmNode> nodes) {
        return cluster(nodes, false);
    }

    static AsmProgramNode shortFirst(final AsmProgramNode program) {
        return lists(program, nodes -> cluster(nodes, true));
    }

    private static List<AsmNode> cluster(final List<AsmNode> nodes, final boolean byLength) {
        final var groups = new ArrayList<List<AsmNode>>();
        if (nodes.stream().allMatch(AsmFunctionNode.class::isInstance)) {
            for (final var node : nodes) {
                if (!closed(((AsmFunctionNode) node).body().children())) return nodes;
                groups.add(List.of(node));
            }
        } else {
            int start = 0;
            for (int i = 1; i <= nodes.size(); i++) {
                if (i < nodes.size() && !(nodes.get(i) instanceof AsmLabelNode)) continue;
                final var part = nodes.subList(start, i);
                if (!closed(part)) return nodes;
                groups.add(part);
                start = i;
            }
        }
        if (groups.size() < 3) return nodes;
        final var tail = groups.subList(1, groups.size());
        if (byLength) {
            for (final var group : tail) {
                final var first = group.getFirst();
                final var symbol = first instanceof AsmFunctionNode fn ? fn.symbol() : ((AsmLabelNode) first).symbol();
                final var body = first instanceof AsmFunctionNode fn ? fn.body().children() : group.subList(1, group.size());
                if (symbol.binding() != AsmBinding.LOCAL || !body.stream().allMatch(AsmInstructionNode.class::isInstance))
                    return nodes;
            }
            tail.sort(Comparator.comparingInt(group -> group.getFirst() instanceof AsmFunctionNode fn
                    ? fn.body().children().size() : group.size()));
        } else tail.sort(Comparator.comparing(group ->
                signature(group.getFirst() instanceof AsmFunctionNode fn ? fn.body().children() : group)));
        return groups.stream().flatMap(Collection::stream).toList();
    }
}

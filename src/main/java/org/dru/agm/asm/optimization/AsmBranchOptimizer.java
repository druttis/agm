package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Local control-flow rewrites. Labels and alignment directives are structural boundaries. */
public final class AsmBranchOptimizer extends AsmRewriterVisitor<Void> {
    private final AsmControlFlow graph;
    private final Set<AsmSymbol> singleUse = new HashSet<>();
    private final Set<AsmSymbol> removed = new HashSet<>();

    private AsmBranchOptimizer(final AsmControlFlow graph, final AsmSymbolAnalysisVisitor.Result refs) {
        this.graph = graph;
        final var counts = new HashMap<AsmSymbol, Integer>();
        for (final var ref : refs.references())
            counts.merge(ref.symbol(), 1, Integer::sum);
        counts.forEach((s, count) -> {
            if (count == 1 && s.binding() == AsmBinding.LOCAL && s.kind() == AsmSymbolKind.LABEL)
                singleUse.add(s);
        });
    }

    public static AsmProgramNode optimize(final AsmProgramNode program) {
        final var graph = AsmControlFlow.build(program);
        final var refs = AsmSymbolAnalysisVisitor.analyze(program);
        if (graph.layoutSensitive() || refs.indirectControl())
            return program;
        final var threading = new AsmBranchOptimizer(graph, refs);
        final var threaded = new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode node, final Void context) {
                if (node.opcode() != JMP && inverse(node.opcode()) == null)
                    return node;
                final var dest = ((AsmSymbolReference) node.operands().getFirst()).symbol();
                final var target = threading.thread(dest);
                return target.equals(dest) ? node : new AsmInstructionNode(node.opcode(), new AsmSymbolReference(target));
            }
        }.visitProgramNode(program, null);
        final var pass = threaded == program ? threading
                : new AsmBranchOptimizer(graph, AsmSymbolAnalysisVisitor.analyze(threaded));
        final var result = pass.visitProgramNode(threaded, null);
        if (pass.removed.isEmpty())
            return result;
        final var symbols = program.symbols();
        final var retained = symbols.symbols().values().stream().filter(s -> !pass.removed.contains(s)).toList();
        return new AsmProgramNode(program.target(), new AsmSymbolTable(retained,
                List.copyOf(symbols.exports().values()), symbols.constants()), result.sections());
    }

    @Override
    public AsmNode visitSectionNode(final AsmSectionNode node, final Void context) {
        return node.withChildren(scan(node.children()));
    }

    @Override
    public AsmNode visitBlockNode(final AsmBlockNode node, final Void context) {
        return node.withChildren(scan(node.children()));
    }

    private static AsmOpcode inverse(final AsmOpcode op) {
        return switch (op) {
            case JE, JZ -> JNE;
            case JNE, JNZ -> JE;
            case JA -> JBE;
            case JBE -> JA;
            case JB, JC -> JAE;
            case JAE, JNC -> JB;
            case JL -> JGE;
            case JGE -> JL;
            case JG -> JLE;
            case JLE -> JG;
            case JO -> JNO;
            case JNO -> JO;
            case JS -> JNS;
            case JNS -> JS;
            case JP -> JNP;
            case JNP -> JP;
            default -> null;
        };
    }

    private static boolean label(final AsmNode node, final AsmSymbol symbol) {
        return node instanceof AsmLabelNode l && l.symbol().equals(symbol);
    }

    private static boolean equalTest(final AsmOpcode op) {
        return op == JE || op == JZ || op == JNE || op == JNZ;
    }

    private static Boolean known(final AsmNode previous, final AsmOpcode op) {
        if (!(previous instanceof AsmInstructionNode p))
            return null;
        if (p.opcode() == CLC || p.opcode() == STC) {
            if (op == JC || op == JB)
                return p.opcode() == STC;
            if (op == JNC || op == JAE)
                return p.opcode() == CLC;
        }
        if ((p.opcode() == CMP || p.opcode() == SUB || p.opcode() == XOR)
                && p.operands().getFirst() instanceof AsmRegister r && p.operands().getLast() == r)
            return switch (op) {
                case JE, JZ, JAE, JNC, JBE, JGE, JLE, JNO, JNS, JP -> true;
                default -> false;
            };
        return null;
    }

    private List<AsmNode> scan(final List<AsmNode> input) {
        final var nodes = new ArrayList<AsmNode>();
        for (final var n : input)
            nodes.add(n.accept(this, null));
        for (int i = 0; i < nodes.size(); i++) {
            if (!(nodes.get(i) instanceof AsmInstructionNode jump))
                continue;
            final var op = jump.opcode();
            final var inverse = inverse(op);
            if (op != JMP && inverse == null)
                continue;
            final var ref = (AsmSymbolReference) jump.operands().getFirst();
            final var dest = ref.symbol();
            if (i + 1 < nodes.size() && label(nodes.get(i + 1), dest)) {
                if (singleUse.contains(dest)) {
                    nodes.remove(i + 1);
                    removed.add(dest);
                }
                nodes.remove(i--);
                continue;
            }
            if (inverse != null && i > 0) {
                final var taken = known(nodes.get(i - 1), op);
                if (taken != null) {
                    if (taken)
                        nodes.set(i, new AsmInstructionNode(JMP, ref));
                    else
                        nodes.remove(i--);
                    continue;
                }
            }
            if (i + 2 < nodes.size() && inverse != null && label(nodes.get(i + 2), dest)
                    && nodes.get(i + 1) instanceof AsmInstructionNode next) {
                if (next.opcode() == JMP) {
                    nodes.set(i, new AsmInstructionNode(inverse, next.operands()));
                    nodes.remove(i + 1);
                    continue;
                }
                if (equalTest(op) && next.opcode() == MOV && select(nodes, i, next, op == JE || op == JZ))
                    continue;
            }
            if (op == JMP && reorder(nodes, i, dest))
                continue;
            if (inverse != null && mergeTail(nodes, i, dest))
                continue;
        }
        return nodes;
    }

    private AsmSymbol thread(final AsmSymbol start) {
        final var seen = new HashSet<AsmSymbol>();
        var current = start;
        while (seen.add(current)) {
            final var index = graph.labels().get(current);
            if (index == null)
                return current;
            final var node = graph.sites().get(index).node();
            if (node.opcode() != JMP)
                return current;
            current = ((AsmSymbolReference) node.operands().getFirst()).symbol();
        }
        return start;
    }

    private boolean select(final List<AsmNode> nodes, final int i, final AsmInstructionNode move,
                           final boolean skipIfZero) {
        if (!(move.operands().getFirst() instanceof AsmRegister dst))
            return false;
        final var src = move.operands().getLast();
        final var target = graph.program().target();
        if (src instanceof AsmRegister && target.supports(AsmFeature.CMOV)
                && dst.size() != AsmOperandSize.BYTE
                && !(target.mode() == AsmMode.BITS64 && dst.size() == AsmOperandSize.DWORD)) {
            nodes.set(i, new AsmInstructionNode(skipIfZero ? CMOVNE : CMOVE, dst, src));
            nodes.remove(i + 1);
            return true;
        }
        if (i > 0 && dst.size() == AsmOperandSize.BYTE && src.equals(new AsmImmediate(1))
                && nodes.get(i - 1) instanceof AsmInstructionNode init && init.opcode() == MOV
                && init.operands().equals(List.of(dst, new AsmImmediate(0)))) {
            nodes.set(i - 1, new AsmInstructionNode(skipIfZero ? SETNE : SETE, dst));
            nodes.subList(i, i + 2).clear();
            return true;
        }
        return false;
    }

    // Only closed, straight-line sequences ending in RET can be moved or shared.
    private static int end(final List<AsmNode> nodes, final int start) {
        for (int i = start; i < nodes.size() && nodes.get(i) instanceof AsmInstructionNode n; i++) {
            if (n.opcode() == RET)
                return i + 1;
            if (n.opcode() == JMP || n.opcode() == CALL || inverse(n.opcode()) != null)
                break;
        }
        return -1;
    }

    private static boolean reorder(final List<AsmNode> nodes, final int i, final AsmSymbol dest) {
        if (i + 1 >= nodes.size() || !(nodes.get(i + 1) instanceof AsmLabelNode))
            return false;
        final int middle = end(nodes, i + 2);
        if (middle < 0 || middle >= nodes.size() || !label(nodes.get(middle), dest))
            return false;
        final int last = end(nodes, middle + 1);
        if (last < 0)
            return false;
        Collections.rotate(nodes.subList(i + 1, last), last - middle);
        nodes.remove(i);
        return true;
    }

    private static boolean mergeTail(final List<AsmNode> nodes, final int i, final AsmSymbol dest) {
        final int middle = end(nodes, i + 1);
        if (middle < 0 || middle >= nodes.size() || !label(nodes.get(middle), dest))
            return false;
        final int last = end(nodes, middle + 1);
        if (last < 0)
            return false;
        final int length = last - middle - 1;
        final int first = middle - length;
        if (first <= i)
            return false;
        for (int j = 0; j < length; j++) {
            final var a = (AsmInstructionNode) nodes.get(first + j);
            final var b = (AsmInstructionNode) nodes.get(middle + 1 + j);
            if (a.opcode() != b.opcode() || a.encoding() != b.encoding() || !a.operands().equals(b.operands()))
                return false;
        }
        nodes.subList(first == i + 1 ? i : first, middle).clear();
        return true;
    }
}

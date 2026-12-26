package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Packs adjacent independent scalar groups under the caller's memory and MXCSR contract. */
public final class AsmVectorizer extends AsmInstructionPass {
    private final Map<Integer, AsmInstructionNode> replacements = new HashMap<>();
    private final BitSet deleted = new BitSet();
    private final AsmValues facts;

    private AsmVectorizer(final AsmProgramNode program) {
        super(program);
        facts = AsmValues.analyze(graph);
        for (final var block : graph.blocks()) {
            for (int i = block.first(); i < block.endExclusive();) {
                final int end = pack(i, block.endExclusive());
                i = end > i ? end : i + 1;
            }
        }
    }

    public static AsmProgramNode vectorize(final AsmProgramNode program) {
        return new AsmVectorizer(program).run();
    }

    private AsmInstructionNode at(final int i) {
        return graph.sites().get(i).node();
    }

    private static AsmOpcode packed(final AsmOpcode op, final boolean single) {
        return switch (op) {
            case ADDSS, ADDSD -> single == (op == ADDSS) ? single ? ADDPS : ADDPD : null;
            case SUBSS, SUBSD -> single == (op == SUBSS) ? single ? SUBPS : SUBPD : null;
            case MULSS, MULSD -> single == (op == MULSS) ? single ? MULPS : MULPD : null;
            case DIVSS, DIVSD -> single == (op == DIVSS) ? single ? DIVPS : DIVPD : null;
            case MINSS, MINSD -> single == (op == MINSS) ? single ? MINPS : MINPD : null;
            case MAXSS, MAXSD -> single == (op == MAXSS) ? single ? MAXPS : MAXPD : null;
            default -> null;
        };
    }

    private static AsmMemory resized(final AsmMemory m, final AsmOperandSize size, final long offset) {
        return new AsmMemory(size, m.addressSize(), m.base(), m.index(), m.scale(), m.displacement() + offset, m.symbol());
    }

    private AsmMemory stream(final int start, final int stride, final int lanes, final int operand) {
        final var args = at(start).operands();
        if (args.size() != 2 || !(args.get(operand) instanceof AsmMemory m)
                || m.base() == AsmRegister.RIP || m.symbol() != null || m.size().bytes() * lanes != 16)
            return null;
        for (int j = 1; j < lanes; j++) {
            final var n = at(start + stride * j);
            if (n.opcode() != at(start).opcode() || n.operands().size() != 2
                    || !n.operands().get(1 - operand).equals(args.get(1 - operand))
                    || !n.operands().get(operand).equals(resized(m, m.size(), (long) j * m.size().bytes())))
                return null;
        }
        return resized(m, AsmOperandSize.OWORD, 0);
    }

    private static AsmOpcode move(final boolean single, final AsmMemory m, final AsmValues.State state) {
        final boolean aligned = AsmAlignment.bytes(m, state) == 16;
        return single ? aligned ? MOVAPS : MOVUPS : aligned ? MOVAPD : MOVUPD;
    }

    private int pack(final int i, final int limit) {
        final var load = at(i);
        final var scalar = load.opcode();
        if (scalar != MOVSS && scalar != MOVSD || load.operands().isEmpty() || !(load.operands().getFirst() instanceof AsmRegister dst))
            return i;
        final boolean single = scalar == MOVSS;
        final int lanes = single ? 4 : 2;
        if (i + 3 * lanes > limit)
            return i;
        final boolean twoLoads = at(i + 1).opcode() == scalar;
        final int stride = twoLoads ? 4 : 3;
        final int end = i + lanes * stride;
        if (end > limit)
            return i;
        for (int j = i; j < end - 1; j++)
            if (!graph.sites().get(j).adjacentNext())
                return i;
        final var arithmetic = at(i + stride - 2);
        final var op = packed(arithmetic.opcode(), single);
        if (op == null || arithmetic.operands().getFirst() != dst || at(i + stride - 1).opcode() != scalar
                || at(i + stride - 1).operands().size() != 2 || at(i + stride - 1).operands().getLast() != dst)
            return i;
        final var left = stream(i, stride, lanes, 1);
        final var right = stream(i + 1, stride, lanes, 1);
        final var output = stream(i + stride - 1, stride, lanes, 0);
        if (left == null || right == null || output == null)
            return i;
        final var target = graph.program().target();
        if (AsmMemoryAlias.compare(left, output, target) != AsmMemoryAlias.DISJOINT
                || AsmMemoryAlias.compare(right, output, target) != AsmMemoryAlias.DISJOINT)
            return i;
        final var state = facts.before().get(i);
        final var code = new ArrayList<AsmInstructionNode>();
        code.add(new AsmInstructionNode(move(single, left, state), dst, left));
        if (twoLoads) {
            if (!(at(i + 1).operands().getFirst() instanceof AsmRegister src) || src == dst
                    || arithmetic.operands().getLast() != src)
                return i;
            for (int j = 1; j < lanes; j++) {
                final var other = at(i + j * stride + 2);
                if (other.opcode() != arithmetic.opcode() || !other.operands().equals(arithmetic.operands()))
                    return i;
            }
            code.add(new AsmInstructionNode(move(single, right, state), src, right));
            code.add(new AsmInstructionNode(op, dst, src));
            code.add(at(end - 3));
        } else {
            if (AsmAlignment.bytes(right, state) != 16)
                return i;
            code.add(new AsmInstructionNode(op, dst, right));
        }
        code.add(new AsmInstructionNode(move(single, output, state), output, dst));
        // Recreate the final scalar load's zeroed upper lanes and the last computed result.
        code.add(new AsmInstructionNode(scalar, dst, at(end - 1).operands().getFirst()));
        for (int j = 0; j < code.size(); j++)
            replacements.put(i + j, code.get(j));
        deleted.set(i + code.size(), end);
        return end;
    }

    @Override
    boolean discard(final int position) {
        return deleted.get(position);
    }

    @Override
    AsmInstructionNode replace(final int position, final AsmInstructionNode instruction) {
        return replacements.getOrDefault(position, instruction);
    }
}

package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Register-only transformations; never elide a memory operand. */
public final class AsmSimdOptimizer extends AsmInstructionPass {
    private final BitSet deleted = new BitSet();
    private final Map<Integer, AsmInstructionNode> replacements = new HashMap<>();

    private AsmSimdOptimizer(final AsmProgramNode program) {
        super(program);
        for (final var block : graph.blocks()) {
            for (int i = block.first(); i < block.endExclusive(); i++) {
                final var site = graph.sites().get(i);
                final var n = site.node();
                final var args = n.operands();
                if (args.size() < 2 || !(args.getFirst() instanceof AsmRegister dst)
                        || !(args.get(1) instanceof AsmRegister src))
                    continue;
                final var op = n.opcode();
                final boolean pair = site.adjacentNext() && i + 1 < block.endExclusive();
                final var next = pair ? graph.sites().get(i + 1).node() : null;
                if (isMove(op)) {
                    if (dst == src)
                        deleted.set(i);
                    else if (pair && next.opcode() == op && (next.operands().equals(args)
                            || next.operands().equals(List.of(src, dst))))
                        deleted.set(++i);
                } else if (op == SHUFPS || op == SHUFPD || op == PSHUFD) {
                    final int control = control(n);
                    if (control == (op == SHUFPD ? 2 : 228)) {
                        if (dst == src)
                            deleted.set(i);
                        else if (op == PSHUFD)
                            replacements.put(i, new AsmInstructionNode(MOVDQA, dst, src));
                    } else if (pair && next.opcode() == op && next.operands().getFirst() == dst
                            && next.operands().get(1) == dst && (op == PSHUFD || dst == src)) {
                        final int bits = op == SHUFPD ? 1 : 2;
                        final int mask = (1 << bits) - 1;
                        int combined = 0;
                        for (int j = 0; j <= mask; j++) {
                            final int source = (control(next) >>> (bits * j)) & mask;
                            combined |= ((control >>> (bits * source)) & mask) << (bits * j);
                        }
                        replacements.put(i, new AsmInstructionNode(op, dst, src, new AsmImmediate(combined)));
                        deleted.set(++i);
                    }
                }
            }
        }
    }

    private static boolean isMove(final AsmOpcode op) {
        return switch (op) {
            case MOVAPS, MOVUPS, MOVAPD, MOVUPD, MOVDQA, MOVDQU, MOVSS, MOVSD -> true;
            default -> false;
        };
    }

    private static int control(final AsmInstructionNode n) {
        return (int) ((AsmImmediate) n.operands().getLast()).value() & (n.opcode() == SHUFPD ? 3 : 255);
    }

    public static AsmProgramNode optimize(final AsmProgramNode program) {
        var current = program;
        while (true) {
            final var next = new AsmSimdOptimizer(current).run();
            if (next == current)
                return next;
            current = next;
        }
    }

    @Override
    boolean discard(final int position) {
        return deleted.get(position);
    }

    @Override
    AsmInstructionNode replace(final int position, final AsmInstructionNode node) {
        return replacements.getOrDefault(position, node);
    }
}

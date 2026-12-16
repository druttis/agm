package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.AsmX87Stack;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.operand.AsmMemory;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.ST0;

/** Local rewrites only on proven stack states, without changing memory rounding boundaries. */
public final class AsmX87OptimizationVisitor extends AsmInstructionPass {
    private final BitSet removed = new BitSet();
    private final BitSet pop = new BitSet();

    private AsmX87OptimizationVisitor(final AsmProgramNode program, final int depth) {
        super(program);
        final var facts = AsmX87Stack.analyze(graph, depth);
        for (final var state : facts.after().values())
            if (state.status() != AsmX87Stack.Status.KNOWN)
                return;
        for (final var block : graph.blocks()) {
            for (int i = block.first(); i + 1 < block.endExclusive(); i++) {
                final var site = graph.sites().get(i);
                if (!site.adjacentNext() || !facts.before().containsKey(i))
                    continue;
                final var a = site.node();
                final var b = graph.sites().get(i + 1).node();
                if (a.opcode() == FXCH && b.opcode() == FXCH && a.operands().equals(b.operands())) {
                    removed.set(i, i + 2);
                    i++;
                } else if (b.opcode() == FSTP && b.operands().getFirst() == ST0) {
                    if (a.opcode() == FST && a.operands().getFirst() instanceof AsmMemory) {
                        pop.set(i);
                        removed.set(++i);
                    } else if (a.opcode() == FLD && a.operands().getFirst() == ST0) {
                        removed.set(i, i + 2);
                        i++;
                    }
                }
            }
        }
    }

    public static AsmProgramNode optimize(final AsmProgramNode program, final int depth) {
        var current = program;
        while (true) {
            final var result = new AsmX87OptimizationVisitor(current, depth).run();
            if (result == current)
                return result;
            current = result;
        }
    }

    @Override
    boolean discard(final int position) {
        return removed.get(position);
    }

    @Override
    AsmInstructionNode replace(final int position, final AsmInstructionNode node) {
        return pop.get(position) ? new AsmInstructionNode(FSTP, node.operands()) : node;
    }
}

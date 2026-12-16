package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Keep every label as a possible entry. Discard only unreachable unlabeled tails. */
public final class AsmDeadCodeVisitor extends AsmInstructionPass {
    private final BitSet reachable = new BitSet();

    private AsmDeadCodeVisitor(final AsmProgramNode program) {
        super(program);
        final var pending = new ArrayDeque<>(graph.labels().values());
        for (int i = 0; i < graph.sites().size(); i++)
            if (i == 0 || !graph.sites().get(i - 1).adjacentNext())
                pending.add(i);
        while (!pending.isEmpty()) {
            final int i = pending.remove();
            if (!reachable.get(i)) {
                reachable.set(i);
                pending.addAll(graph.sites().get(i).successors());
            }
        }
    }

    public static AsmProgramNode optimize(final AsmProgramNode program) {
        return new AsmDeadCodeVisitor(program).run();
    }

    @Override
    boolean discard(final int position) {
        return !reachable.get(position);
    }
}

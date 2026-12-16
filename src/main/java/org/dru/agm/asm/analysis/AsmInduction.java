package org.dru.agm.asm.analysis;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** A single unconditional register update per natural-loop iteration, modulo register width. */
public record AsmInduction(int header, int update, AsmRegister register, long step) {
    public static List<AsmInduction> analyze(final AsmControlFlow graph) {
        final var dom = AsmDominators.analyze(graph);
        final var result = new ArrayList<AsmInduction>();
        for (final var loop : dom.loops()) {
            if (loop.body().stream().anyMatch(i -> graph.sites().get(i).node().opcode() == CALL))
                continue;
            for (final int i : new TreeSet<>(loop.body())) {
                final var node = graph.sites().get(i).node();
                if (node.operands().isEmpty() || !(node.operands().getFirst() instanceof AsmRegister r))
                    continue;
                final long step = switch (node.opcode()) {
                    case INC -> 1;
                    case DEC -> -1;
                    case ADD, SUB -> node.operands().getLast() instanceof AsmImmediate k
                            ? node.opcode() == ADD ? k.value() : -k.value() : 0;
                    default -> 0;
                };
                if (step == 0 || !loop.latches().stream().allMatch(l -> dom.dominates(i, l)))
                    continue;
                if (loop.body().stream().anyMatch(j -> j != i && graph.sites().get(j).effects()
                        .writes().stream().anyMatch(r::overlaps)))
                    continue;
                if (dom.loops().stream().anyMatch(inner -> inner.header() != loop.header()
                        && loop.body().contains(inner.header()) && inner.body().contains(i)))
                    continue;
                result.add(new AsmInduction(loop.header(), i, r, step));
            }
        }
        return List.copyOf(result);
    }
}

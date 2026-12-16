package org.dru.agm.asm.analysis;

import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.x86.AsmRegisterFamily;

import java.util.*;

/** Bidirectional instruction dependencies. ENTRY denotes values from outside the graph. */
public record AsmDefUse(Map<Integer, Set<Integer>> definitionsOf, Map<Integer, Set<Integer>> usesOf) {
    public static AsmDefUse analyze(final AsmControlFlow graph) {
        final var facts = AsmReachingDefinitions.analyze(graph);
        final var definitions = new HashMap<Integer, Set<Integer>>();
        final var uses = new HashMap<Integer, Set<Integer>>();
        facts.before().forEach((index, state) -> {
            final var effects = graph.sites().get(index).effects();
            final var inputs = new HashSet<Integer>();
            if (effects.flow() == AsmEffects.Flow.CALL)
                inputs.addAll(state.allInputs());
            for (final var r : effects.reads()) {
                final int mask = r.family() == AsmRegisterFamily.XMM
                        ? AsmSimdAccess.analyze(graph.sites().get(index).node(), graph.program().target())
                                .reads().getOrDefault(r, 0)
                        : -1;
                inputs.addAll(state.register(r, mask));
            }
            effects.flagsRead().forEach(f -> inputs.addAll(state.flag(f)));
            if (effects.readsMemory())
                inputs.addAll(state.memory());
            definitions.put(index, Set.copyOf(inputs));
            uses.computeIfAbsent(index, ignored -> new HashSet<>());
            for (final int def : inputs)
                uses.computeIfAbsent(def, ignored -> new HashSet<>()).add(index);
        });
        uses.replaceAll((index, indices) -> Set.copyOf(indices));
        return new AsmDefUse(Map.copyOf(definitions), Map.copyOf(uses));
    }
}

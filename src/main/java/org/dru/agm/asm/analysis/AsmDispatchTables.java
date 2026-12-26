package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmEffects.Flow;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.AsmMemory;

import java.util.*;

/** Static pointer initializers are possible targets. Writable tables always retain an unknown edge. */
public record AsmDispatchTables(Map<Integer, Targets> sites) {
    public record Targets(AsmSymbol table, long first, long last, Set<AsmSymbol> known, boolean unknown) {}

    public static AsmDispatchTables analyze(final AsmControlFlow graph) {
        final var result = new LinkedHashMap<Integer, Targets>();
        // The relocatable-code contract restricts computed entries to declared symbols.
        final var roots = new TreeSet<>(graph.labels().values());
        for (int i = 0; i < graph.sites().size(); i++)
            if (i == 0 || !graph.sites().get(i - 1).adjacentNext()) roots.add(i);
        final var values = AsmValues.analyze(graph, roots);
        for (int i = 0; i < graph.sites().size(); i++) {
            final var site = graph.sites().get(i);
            final var flow = site.effects().flow();
            if (flow != Flow.CALL && flow != Flow.JUMP) continue;
            if (site.node().operands().isEmpty() || !(site.node().operands().getFirst() instanceof AsmMemory m) || m.symbol() == null
                    || m.base() != null || m.index() == null || m.displacement() != 0
                    || m.scale() != m.size().bytes() || m.index().size().bits() != 32) continue;
            final var state = values.before().get(i);
            final var bits = state == null ? new AsmKnownBits(m.index().size().bits(), 0, 0) : state.bits(m.index());
            final long first = bits.unsignedMin().longValueExact();
            final long last = bits.unsignedMax().longValueExact();
            final var known = new LinkedHashSet<AsmSymbol>();
            boolean unknown = true;
            for (final var section : graph.program().sections()) {
                boolean collecting = false;
                long count = 0;
                long matched = 0;
                for (final var node : section.children()) {
                    if (!collecting) {
                        collecting = node instanceof AsmLabelNode label && label.symbol().equals(m.symbol());
                        continue;
                    }
                    if (!(node instanceof AsmDataNode data) || data.size() != m.size()) break;
                    for (final var entry : data.references().entrySet()) {
                        if (data.subtrahends().containsKey(entry.getKey())) continue;
                        final long index = count + entry.getKey();
                        final var ref = entry.getValue();
                        if (index >= first && index <= last && ref.addend() == 0
                                && graph.labels().containsKey(ref.symbol())) {
                            known.add(ref.symbol());
                            matched++;
                        }
                    }
                    count += data.bytes().length / m.scale();
                }
                if (collecting) {
                    unknown = section.section().flags().contains(AsmSectionFlag.WRITE)
                            || last >= count || matched != last - first + 1;
                    break;
                }
            }
            result.put(i, new Targets(m.symbol(), first, last, Set.copyOf(known), unknown));
        }
        return new AsmDispatchTables(Map.copyOf(result));
    }
}

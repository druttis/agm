package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmEffects.Flow;
import org.dru.agm.asm.module.AsmBinding;
import org.dru.agm.asm.operand.AsmSymbolReference;

import java.util.*;
import java.util.function.*;

/** Shared intraprocedural worklist. Absent indices are unreachable. */
final class AsmForward {
    private AsmForward() {}

    record Result<T>(Map<Integer, T> before, Map<Integer, T> after) {}

    static Set<Integer> entries(final AsmControlFlow graph) {
        final var entries = new TreeSet<Integer>();
        graph.program().accept(new AsmAbstractVisitor<Void, Void>() {
            private int index;
            private boolean entry;

            @Override
            protected Void visitNode(final AsmNode node, final Void context) {
                if (node instanceof AsmSectionNode || node instanceof AsmFunctionNode || node instanceof AsmDataNode)
                    entry = true;
                if (node instanceof AsmInstructionNode) {
                    if (entry)
                        entries.add(index);
                    entry = false;
                    index++;
                }
                return null;
            }
        }, null);
        graph.labels().forEach((symbol, index) -> {
            if (symbol.binding() == AsmBinding.GLOBAL)
                entries.add(index);
        });
        for (final var site : graph.sites()) {
            final var flow = site.effects().flow();
            if (flow == Flow.CALL && site.target() != null)
                entries.add(site.target());
            if (flow == Flow.NEXT)
                continue;
            if (flow != Flow.RETURN && (site.node().operands().isEmpty() || !(site.node().operands().getFirst() instanceof AsmSymbolReference ref)
                    || ref.addend() != 0)) {
                // A computed transfer may enter at any instruction.
                for (int i = 0; i < graph.sites().size(); i++)
                    entries.add(i);
                break;
            }
        }
        return entries;
    }

    static <T> Result<T> solve(final AsmControlFlow graph, final IntFunction<T> initial,
                               final BinaryOperator<T> join, final BiFunction<Integer, T, T> transfer) {
        return solve(graph, entries(graph), initial, join, transfer);
    }

    static <T> Result<T> solve(final AsmControlFlow graph, final Set<Integer> roots,
                               final IntFunction<T> initial, final BinaryOperator<T> join,
                               final BiFunction<Integer, T, T> transfer) {
        return solve(graph, roots, initial, join, transfer, (site, next, out) -> out);
    }

    interface Edge<T> {
        /** Null means infeasible for this state. A wider state revisits the edge. */
        T refine(AsmControlFlow.Site site, int next, T out);
    }

    static <T> Result<T> solve(final AsmControlFlow graph, final Set<Integer> roots,
                               final IntFunction<T> initial, final BinaryOperator<T> join,
                               final BiFunction<Integer, T, T> transfer, final Edge<T> edge) {
        final var before = new HashMap<Integer, T>();
        final var after = new HashMap<Integer, T>();
        final var pending = new ArrayDeque<Integer>();
        final var queued = new BitSet();
        for (final int entry : roots) {
            before.put(entry, initial.apply(entry));
            pending.add(entry);
            queued.set(entry);
        }
        while (!pending.isEmpty()) {
            final int i = pending.remove();
            queued.clear(i);
            final var out = transfer.apply(i, before.get(i));
            if (out.equals(after.put(i, out)))
                continue;
            for (final int next : graph.sites().get(i).successors()) {
                final var old = before.get(next);
                final var incoming = edge.refine(graph.sites().get(i), next, out);
                if (incoming == null) continue;
                final var merged = old == null ? incoming : join.apply(old, incoming);
                if (!merged.equals(old)) {
                    before.put(next, merged);
                    if (!queued.get(next)) {
                        queued.set(next);
                        pending.add(next);
                    }
                }
            }
        }
        return new Result<>(Map.copyOf(before), Map.copyOf(after));
    }
}

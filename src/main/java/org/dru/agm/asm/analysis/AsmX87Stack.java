package org.dru.agm.asm.analysis;

import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.module.AsmBinding;
import org.dru.agm.asm.x86.AsmRegister;
import org.dru.agm.asm.x86.AsmRegisterFamily;

import java.util.*;

/** Stack provenance in ST0-first order. Integers identify producing instructions,
 * values -1 through -8 identify input slots and -9-index identifies an FXTRACT exponent. A conflict never authorizes a rewrite. */
public record AsmX87Stack(Map<Integer, State> before, Map<Integer, State> after) {
    public enum Status { KNOWN, UNKNOWN, UNDERFLOW, OVERFLOW, DEPTH_CONFLICT, ORDER_CONFLICT }

    public record State(Status status, List<Integer> slots) {
        public State {
            slots = List.copyOf(slots);
        }
    }

    private static State unknown(final Status status) {
        return new State(status, List.of());
    }

    private static State merge(final State first, final State incoming) {
        if (first == null || first.equals(incoming))
            return incoming;
        if (first.status() != Status.KNOWN)
            return first;
        if (incoming.status() != Status.KNOWN)
            return unknown(Status.UNKNOWN);
        return unknown(first.slots().size() == incoming.slots().size()
                ? Status.ORDER_CONFLICT : Status.DEPTH_CONFLICT);
    }

    /** Assume the specified incoming depth at module entries and direct call targets. */
    public static AsmX87Stack analyze(final AsmControlFlow graph, final int entryDepth) {
        if (entryDepth < 0 || entryDepth > 8)
            throw new IllegalArgumentException("Invalid x87 entry depth");
        final var input = new ArrayList<Integer>();
        for (int i = 1; i <= entryDepth; i++)
            input.add(-i);
        final var initial = new State(Status.KNOWN, input);
        final var before = new HashMap<Integer, State>();
        final var after = new HashMap<Integer, State>();
        final var pending = new ArrayDeque<Integer>();
        final var roots = new TreeSet<Integer>();
        graph.labels().forEach((symbol, index) -> {
            if (symbol.binding() == AsmBinding.GLOBAL)
                roots.add(index);
        });
        for (int i = 0; i < graph.sites().size(); i++) {
            final var site = graph.sites().get(i);
            if (i == 0 || graph.sites().get(i - 1).unknownExit())
                roots.add(i);
            if (site.effects().flow() == AsmEffects.Flow.CALL && site.target() != null)
                roots.add(site.target());
        }
        final boolean opaque = graph.layoutSensitive()
                || AsmSymbolAnalysisVisitor.analyze(graph.program()).indirectControl();
        for (final int root : roots) {
            before.put(root, opaque ? unknown(Status.UNKNOWN) : initial);
            pending.add(root);
        }
        while (!pending.isEmpty()) {
            final int i = pending.remove();
            final var site = graph.sites().get(i);
            final var state = transfer(site, i, before.get(i));
            if (state.equals(after.put(i, state)))
                continue;
            for (final int next : site.successors()) {
                final var merged = merge(before.get(next), state);
                if (!merged.equals(before.put(next, merged)))
                    pending.add(next);
            }
        }
        return new AsmX87Stack(Map.copyOf(before), Map.copyOf(after));
    }

    private static State transfer(final AsmControlFlow.Site site, final int index, final State input) {
        final var effects = site.effects();
        final var node = site.node();
        if (node.opcode() == AsmOpcode.EMMS || effects.fpuState() == AsmEffects.FpuState.X87_RESET)
            return new State(Status.KNOWN, List.of());
        if (effects.fpuState() == AsmEffects.FpuState.X87_RESTORE
                || effects.fpuState() == AsmEffects.FpuState.X87_REMAP
                || effects.flow() == AsmEffects.Flow.CALL || effects.fpuState() == AsmEffects.FpuState.MMX)
            return unknown(Status.UNKNOWN);
        if (input.status() != Status.KNOWN || !effects.fpuState().x87() || node.opcode() == AsmOpcode.FXAM)
            return input;
        final var slots = new ArrayList<>(input.slots());
        for (final var r : effects.reads())
            if (r.family() == AsmRegisterFamily.X87 && r.index() >= slots.size())
                return unknown(Status.UNDERFLOW);
        if (effects.fpuState() == AsmEffects.FpuState.X87_CONDITIONAL_PUSH)
            return unknown(Status.UNKNOWN);
        if (effects.x87Delta() > 0) {
            if (node.opcode() == AsmOpcode.FXTRACT) slots.set(0, -9 - index);
            if (slots.size() == 8)
                return unknown(Status.OVERFLOW);
            if (node.opcode() == AsmOpcode.FLD && node.operands().getFirst() instanceof AsmRegister r)
                slots.addFirst(slots.get(r.index()));
            else
                slots.addFirst(index);
        } else {
            if (node.opcode() == AsmOpcode.FXCH) {
                Collections.swap(slots, 0, ((AsmRegister) node.operands().getFirst()).index());
            } else {
                for (final var r : effects.writes()) {
                    if (r.family() != AsmRegisterFamily.X87)
                        continue;
                    if (r.index() >= slots.size())
                        return unknown(Status.UNDERFLOW);
                    final boolean copy = node.opcode() == AsmOpcode.FST || node.opcode() == AsmOpcode.FSTP;
                    slots.set(r.index(), copy ? slots.getFirst() : index);
                }
            }
            for (int i = 0; i < -effects.x87Delta(); i++) slots.removeFirst();
        }
        return new State(Status.KNOWN, slots);
    }
}

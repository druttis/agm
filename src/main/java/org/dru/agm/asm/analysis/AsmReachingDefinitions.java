package org.dru.agm.asm.analysis;

import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.x86.*;

import java.util.*;

/** May-definitions by instruction occurrence. Memory writes are weak updates. */
public record AsmReachingDefinitions(Map<Integer, State> before, Map<Integer, State> after) {
    public static final int ENTRY = -1;
    private static final Set<Integer> INPUT = Set.of(ENTRY);

    private record Lane(AsmRegisterFamily family, int index, int part) {}
    private enum Storage { MEMORY }

    private static List<Lane> lanes(final AsmRegister r, final boolean widen) {
        if (r.family() != AsmRegisterFamily.GPR && r.family() != AsmRegisterFamily.XMM)
            return List.of(new Lane(r.family(), r.index(), 0));
        final int first = r.bitOffset() / 8;
        final int limit = widen && r.size() == AsmOperandSize.DWORD ? 8 : first + r.size().bytes();
        final var result = new ArrayList<Lane>();
        for (int b = first; b < limit; b++)
            result.add(new Lane(r.family(), r.index(), b));
        return result;
    }

    public static final class State {
        private final Map<Object, Set<Integer>> definitions;
        private final Set<Integer> fallback;

        private State(final Map<Object, Set<Integer>> map, final Set<Integer> fallback) {
            definitions = Map.copyOf(map);
            this.fallback = fallback;
        }

        private Set<Integer> get(final Object key) {
            return definitions.getOrDefault(key, fallback);
        }

        public Set<Integer> register(final AsmRegister r) {
            return register(r, -1);
        }

        public Set<Integer> register(final AsmRegister r, final int byteMask) {
            final var result = new HashSet<Integer>();
            for (final var lane : lanes(r, false))
                if ((byteMask & (1 << lane.part())) != 0)
                    result.addAll(get(lane));
            return Set.copyOf(result);
        }

        public Set<Integer> flag(final Flag flag) {
            return get(flag);
        }

        public Set<Integer> memory() {
            return get(Storage.MEMORY);
        }

        Set<Integer> allInputs() {
            final var result = new HashSet<>(fallback);
            definitions.values().forEach(result::addAll);
            return result;
        }

        private State join(final State other) {
            final var merged = new HashMap<Object, Set<Integer>>();
            final var keys = new HashSet<>(definitions.keySet());
            keys.addAll(other.definitions.keySet());
            for (final var key : keys)
                merged.put(key, union(get(key), other.get(key)));
            return new State(merged, union(fallback, other.fallback));
        }

        @Override
        public boolean equals(final Object other) {
            return other instanceof State s && definitions.equals(s.definitions) && fallback.equals(s.fallback);
        }

        @Override
        public int hashCode() {
            return Objects.hash(definitions, fallback);
        }
    }

    private static Set<Integer> union(final Set<Integer> a, final Set<Integer> b) {
        if (a.containsAll(b))
            return a;
        final var result = new HashSet<>(a);
        result.addAll(b);
        return Set.copyOf(result);
    }

    public static AsmReachingDefinitions analyze(final AsmControlFlow graph) {
        final var result = AsmForward.solve(graph, ignored -> new State(Map.of(), INPUT), State::join,
                (i, state) -> transfer(graph, i, state));
        return new AsmReachingDefinitions(result.before(), result.after());
    }

    private static State transfer(final AsmControlFlow graph, final int i, final State in) {
        final var effect = graph.sites().get(i).effects();
        final var id = Set.of(i);
        if (effect.flow() == AsmEffects.Flow.CALL)
            return in.join(new State(Map.of(), id));
        final var out = new HashMap<>(in.definitions);
        final boolean widen = graph.program().target().mode() == AsmMode.BITS64;
        for (final var r : effect.writes()) {
            final int mask = r.family() == AsmRegisterFamily.XMM
                    ? AsmSimdAccess.analyze(graph.sites().get(i).node(), graph.program().target()).writes().get(r)
                    : -1;
            for (final var lane : lanes(r, widen)) {
                if ((mask & (1 << lane.part())) == 0)
                    continue;
                final var op = graph.sites().get(i).node().opcode();
                out.put(lane, op.conditionalMove() || op.repeated() ? union(id, in.get(lane)) : id);
            }
        }
        final boolean conditional = graph.sites().get(i).node().opcode().repeated() || switch (graph.sites().get(i).node().opcode()) {
            case SHL, SAL, SHR, SAR, SHLD, SHRD, ROL, ROR, RCL, RCR -> graph.sites().get(i).node().operands().getLast() == AsmRegister.CL;
            default -> false;
        };
        for (final var f : effect.flagsWritten())
            out.put(f, conditional ? union(id, in.flag(f)) : id);
        for (final var f : effect.flagsUndefined())
            out.put(f, conditional ? union(id, in.flag(f)) : id);
        if (effect.writesMemory())
            out.put(Storage.MEMORY, union(id, in.memory()));
        if (effect.x87Delta() != 0 || effect.fpuState() == AsmEffects.FpuState.MMX
                || effect.fpuState() == AsmEffects.FpuState.EMPTY_TAGS || effect.fpuState().x87()) {
            final var bank = EnumSet.range(AsmRegister.ST0, AsmRegister.MM7);
            final var all = new HashSet<>(id);
            for (final var r : bank)
                all.addAll(in.register(r));
            final var possible = Set.copyOf(all);
            for (final var r : bank)
                out.put(lanes(r, false).getFirst(), possible);
        }
        return new State(out, in.fallback);
    }
}

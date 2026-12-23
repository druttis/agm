package org.dru.agm.asm.verification;

import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.verification.AsmRegression.Difference;
import org.dru.agm.asm.x86.*;

import java.util.*;

/** Observable state for one concrete comparison. Ranges are unsigned byte intervals. */
public record AsmObservations(Set<AsmRegister> registers, Set<Flag> flags, List<Range> memory,
                              boolean exit, boolean fault) {
    public record Range(long start, long length) {
        public Range {
            if (length <= 0 || Long.compareUnsigned(start + length - 1, start) < 0)
                throw new IllegalArgumentException("Expected a nonempty, nonwrapping range");
        }

        boolean contains(final long address) {
            return Long.compareUnsigned(address - start, length) < 0;
        }
    }

    public AsmObservations {
        registers = Set.copyOf(registers);
        flags = Set.copyOf(flags);
        memory = List.copyOf(memory);
        if (registers.stream().anyMatch(r -> r.family() != AsmRegisterFamily.GPR))
            throw new IllegalArgumentException("Expected general purpose registers");
        if (registers.isEmpty() && flags.isEmpty() && memory.isEmpty() && !exit && !fault)
            throw new IllegalArgumentException("No observations");
    }

    private static long read(final AsmEmulator.State state, final AsmRegister r) {
        return state.registers().get(r.index()) >>> r.bitOffset() & (-1L >>> (64 - r.size().bits()));
    }

    /** Both executions start from the same memory image. Only explicit cells can change. */
    public Optional<Difference> difference(final AsmRegression.Replay replay) {
        if (!replay.complete()) throw new IllegalStateException("Incomplete replay");
        final var a = replay.original().state();
        final var b = replay.candidate().state();
        if (fault && !Objects.equals(a.fault(), b.fault()))
            return Optional.of(new Difference("fault", a.fault(), b.fault()));
        if (exit && !replay.original().exit().equals(replay.candidate().exit()))
            return Optional.of(new Difference("exit", replay.original().exit(), replay.candidate().exit()));
        for (final var r : AsmRegister.values())
            if (registers.contains(r) && read(a, r) != read(b, r))
                return Optional.of(new Difference(r.name(), read(a, r), read(b, r)));
        for (final var f : Flag.values())
            if (flags.contains(f) && !Objects.equals(a.flags().get(f), b.flags().get(f)))
                return Optional.of(new Difference(f.name(), a.flags().get(f), b.flags().get(f)));
        if (memory.isEmpty()) return Optional.empty();
        if (!a.memory().fallback().equals(b.memory().fallback()) || !Objects.equals(a.memory().seed(), b.memory().seed()))
            throw new IllegalArgumentException("Different initial memory mappings");
        final var addresses = new TreeSet<Long>(Long::compareUnsigned);
        addresses.addAll(a.memory().cells().keySet());
        addresses.addAll(b.memory().cells().keySet());
        for (final long address : addresses)
            if (memory.stream().anyMatch(range -> range.contains(address))
                    && !a.memory().at(address).equals(b.memory().at(address)))
                return Optional.of(new Difference("byte[" + Long.toUnsignedString(address) + "]",
                        a.memory().at(address), b.memory().at(address)));
        return Optional.empty();
    }
}

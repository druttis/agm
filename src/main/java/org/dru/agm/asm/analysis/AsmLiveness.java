package org.dru.agm.asm.analysis;

import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.x86.AsmRegister;

import java.util.*;

/** Backward may-liveness. Unknown transfers and opaque calls observe all state. */
public record AsmLiveness(List<Live> before, List<Live> after) {
    public record Live(Set<AsmRegister> registers, Set<Flag> flags) {
        public Live {
            registers = Set.copyOf(registers);
            flags = Set.copyOf(flags);
        }

        public boolean overlaps(final AsmRegister register) {
            return registers.stream().anyMatch(register::overlaps);
        }
    }

    private static final Live EMPTY = new Live(Set.of(), Set.of());
    private static final Live ALL = new Live(EnumSet.allOf(AsmRegister.class), EnumSet.allOf(Flag.class));

    public static AsmLiveness analyze(final AsmControlFlow graph) {
        return analyze(graph, ALL);
    }

    /** The caller can supply a narrower return contract when the ABI is known. */
    public static AsmLiveness analyze(final AsmControlFlow graph, final Live returns) {
        final var mode = graph.program().target().mode();
        final int count = graph.sites().size();
        final var before = new ArrayList<>(Collections.nCopies(count, EMPTY));
        final var after = new ArrayList<>(before);
        final var predecessors = new ArrayList<List<Integer>>();
        final var pending = new ArrayDeque<Integer>();
        final var queued = new BitSet(count);
        for (int i = 0; i < count; i++)
            predecessors.add(new ArrayList<>());
        for (int i = count - 1; i >= 0; i--) {
            for (final int next : graph.sites().get(i).successors())
                predecessors.get(next).add(i);
            pending.add(i);
            queued.set(i);
        }
        while (!pending.isEmpty()) {
            final int i = pending.remove();
            queued.clear(i);
            final var site = graph.sites().get(i);
            final var effect = site.effects();
            final var registers = EnumSet.noneOf(AsmRegister.class);
            final var flags = EnumSet.noneOf(Flag.class);
            final var boundary = site.unknownExit() ? ALL
                    : effect.flow() == AsmEffects.Flow.RETURN ? returns : EMPTY;
            registers.addAll(boundary.registers());
            flags.addAll(boundary.flags());
            for (final int next : site.successors()) {
                registers.addAll(before.get(next).registers());
                flags.addAll(before.get(next).flags());
            }
            after.set(i, new Live(registers, flags));
            if (!site.node().opcode().repeated())
                for (final var write : effect.writes())
                    registers.removeIf(r -> write.writeCovers(r, mode));
            registers.addAll(effect.reads());
            flags.removeAll(effect.flagsWritten());
            flags.removeAll(effect.flagsUndefined());
            flags.addAll(effect.flagsRead());
            // Relative ST indices move on push/pop. Keep the aliased bank live across transitions.
            if (effect.x87Delta() != 0 || effect.fpuState() == AsmEffects.FpuState.X87_REMAP
                    || effect.fpuState() == AsmEffects.FpuState.X87_CONDITIONAL_PUSH || effect.fpuState() == AsmEffects.FpuState.MMX
                    || effect.fpuState() == AsmEffects.FpuState.EMPTY_TAGS)
                registers.addAll(EnumSet.range(AsmRegister.ST0, AsmRegister.MM7));
            final var input = effect.flow() == AsmEffects.Flow.CALL ? ALL : new Live(registers, flags);
            if (!input.equals(before.set(i, input))) {
                for (final int previous : predecessors.get(i))
                    if (!queued.get(previous)) {
                        pending.add(previous);
                        queued.set(previous);
                    }
            }
        }
        return new AsmLiveness(List.copyOf(before), List.copyOf(after));
    }
}

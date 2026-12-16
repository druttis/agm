package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.x86.*;

/** Approximate issue resources, not cycle-accurate microarchitectures.
 * Integer multiply reference: https://uops.info/html-instr/IMUL_R64_R64.html */
public enum AsmProcessor {
    SKYLAKE(4, 1), ZEN5(6, 3);

    public enum Unit { INTEGER, MULTIPLY, DIVIDE, VECTOR, MEMORY, CONTROL }
    public record Timing(Unit unit, int latency, int interval, int lanes) {
        public double reciprocalThroughput() {
            return (double) interval / lanes;
        }
    }

    private final int width;
    private final int multipliers;

    AsmProcessor(final int width, final int multipliers) {
        this.width = width;
        this.multipliers = multipliers;
    }

    public int width() {
        return width;
    }

    public Timing timing(final AsmControlFlow.Site site) {
        final var e = site.effects();
        if (e.flow() != AsmEffects.Flow.NEXT)
            return new Timing(Unit.CONTROL, 1, 1, 1);
        final var t = switch (site.node().opcode()) {
            case IMUL, MUL -> new Timing(Unit.MULTIPLY, 3, 1, multipliers);
            case IDIV, DIV, FDIV, FDIVP, FDIVR, FDIVRP, DIVSS, DIVSD, DIVPS, DIVPD,
                    SQRTSS, SQRTSD, SQRTPS, SQRTPD, FSQRT -> new Timing(Unit.DIVIDE, 16, 8, 1);
            default -> {
                if (e.fpuState() != AsmEffects.FpuState.NONE || site.node().operands().stream()
                        .anyMatch(a -> a instanceof AsmRegister r && r.family() != AsmRegisterFamily.GPR))
                    yield new Timing(Unit.VECTOR, 4, 1, 2);
                if (e.readsMemory() || e.writesMemory())
                    yield new Timing(Unit.MEMORY, 1, 1, 2);
                yield new Timing(Unit.INTEGER, 1, 1, width);
            }
        };
        return e.readsMemory() ? new Timing(t.unit(), t.latency() + 4, t.interval(), t.lanes()) : t;
    }
}

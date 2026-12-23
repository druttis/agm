package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.operand.AsmImmediate;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmConvergenceTest {
    private static final AsmTarget TARGET = new AsmTarget(AsmMode.BITS32, Set.of());

    private static AsmProgramNode constant(final long value) {
        return new AsmSequence(TARGET, List.of(new AsmInstructionNode(MOV, EAX, new AsmImmediate(value)))).program();
    }

    private static long value(final AsmProgramNode program) {
        return ((AsmImmediate) AsmSequence.from(program).code().getFirst().operands().getLast()).value();
    }

    @Test
    void reportsCycleAndLimitEvenWithFreshNodes() {
        final var toggle = new AsmOptimizer.Pass("toggle", p -> constant(1 - value(p)));
        final var cycle = assertThrows(IllegalStateException.class,
                () -> AsmOptimizer.converge(constant(0), 5, List.of(toggle)));
        assertTrue(cycle.getMessage().contains("cycle 0 -> 2"));
        assertTrue(cycle.getMessage().contains("toggle"));
        final var increase = new AsmOptimizer.Pass("increase", p -> constant(1 + value(p)));
        final var limit = assertThrows(IllegalStateException.class,
                () -> AsmOptimizer.converge(constant(0), 3, List.of(increase)));
        assertTrue(limit.getMessage().contains("limit 3"));
        assertTrue(limit.getMessage().contains("increase"));
    }

    @Test
    void largeProgramsReachFixedPoint() {
        for (final var mode : AsmMode.values()) {
            final var target = new AsmTarget(mode, Set.of());
            final var code = new ArrayList<>(AsmSequence.random(target, 42, 512).code());
            code.addAll(Collections.nCopies(512, new AsmInstructionNode(MOV, AX, AX)));
            final var source = new AsmSequence(target, code);
            final var result = AsmOptimizer.optimize(source.program());
            assertSame(result, AsmOptimizer.optimize(result));
            final var optimized = AsmSequence.from(result);
            assertTrue(optimized.code().size() < code.size());
            assertTrue(AsmEmulator.compare(source, optimized, 123, 8).isEmpty());
        }
    }
}

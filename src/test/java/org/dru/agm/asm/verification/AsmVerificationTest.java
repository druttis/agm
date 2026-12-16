package org.dru.agm.asm.verification;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.junit.jupiter.api.Test;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmVerificationTest {
    private static final AsmTarget LONG = new AsmTarget(AsmMode.BITS64, Set.of());

    private static AsmInstructionNode op(final AsmOpcode op, final AsmOperand... args) {
        return new AsmInstructionNode(op, args);
    }

    private static AsmSequence seq(final AsmInstructionNode... nodes) {
        return new AsmSequence(LONG, List.of(nodes));
    }

    @Test
    void randomProgramsAgainstOptimizer() {
        for (final var mode : AsmMode.values()) {
            final var target = new AsmTarget(mode, Set.of());
            for (int seed = 0; seed < 100; seed++) {
                final var input = AsmSequence.random(target, seed, 8);
                final var result = AsmSequence.from(AsmOptimizer.optimize(input.program()));
                final var mismatch = AsmEmulator.compare(input, result, seed, 16);
                assertTrue(mismatch.isEmpty(), mode + " seed " + seed + " " + mismatch);
                if (seed < 3)
                    assertTrue(AsmSymbolic.equivalent(input, result));
            }
        }
    }

    @Test
    void reproduceRandomSequenceAndCounterexample() {
        final var a = AsmSequence.random(LONG, 42, 16);
        final var b = AsmSequence.random(LONG, 42, 16);
        assertTrue(AsmEmulator.compare(a, b, 7, 32).isEmpty());
        final var mismatch = AsmEmulator.compare(seq(op(INC, EAX)), seq(), 1, 4);
        assertTrue(mismatch.isPresent());
        assertEquals(mismatch, AsmEmulator.compare(seq(op(INC, EAX)), seq(), 1, 4));
    }

    @Test
    void aliasingOverflowAndCarry() {
        final var code = seq(op(MOV, RAX, new AsmImmediate(-1)), op(MOV, AH, new AsmImmediate(127)),
                op(ADD, AH, new AsmImmediate(1)));
        final var state = AsmEmulator.run(code, AsmEmulator.State.random(4));
        assertEquals(0xffff_ffff_ffff_80ffL, state.registers().getFirst());
        for (final var flag : Flag.values())
            assertEquals(Set.of(Flag.OF, Flag.SF, Flag.AF).contains(flag), state.flags().get(flag));
        assertFalse(AsmSymbolic.equivalent(seq(op(MOV, EAX, EAX)), seq()));
        assertTrue(AsmSymbolic.equivalent(seq(op(MOV, AH, AH)), seq()));
        assertFalse(AsmSymbolic.equivalent(seq(op(ADD, EAX, new AsmImmediate(1))), seq(op(INC, EAX))));
        assertFalse(AsmSymbolic.equivalent(seq(op(XOR, EAX, EAX)), seq(op(SUB, EAX, EAX))));
        assertTrue(AsmSymbolic.equivalent(seq(op(NEG, RAX)),
                seq(op(MOV, RAX, RAX), op(NEG, RAX))));
    }

    @Test
    void synthesizeAndReuseVerifiedRule() {
        final var input = seq(op(MOV, EAX, new AsmImmediate(0)), op(NOT, EAX));
        assertTrue(AsmSuperoptimizer.discover(input, 1).isEmpty());
        final var rule = AsmSuperoptimizer.discover(input, 256).orElseThrow();
        assertEquals(1, rule.after().code().size());
        assertEquals(List.of(EAX, new AsmImmediate(-1)), rule.after().code().getFirst().operands());
        final var longer = seq(op(MOV, EAX, new AsmImmediate(0)), op(NOT, EAX), op(ADD, EDX, EAX));
        final var result = rule.apply(longer);
        assertEquals(2, result.code().size());
        assertTrue(AsmSymbolic.equivalent(longer, result));
        assertTrue(AsmEmulator.compare(longer, result, 17, 100).isEmpty());
        assertEquals(1, AsmSequence.from(AsmOptimizer.superoptimize(input.program(), 256)).code().size());
    }

    @Test
    void proveDeletionAndTwoInstructionReplacement() {
        final var empty = seq(op(NOT, AX), op(NOT, AX));
        assertTrue(AsmSuperoptimizer.discover(empty, 1).orElseThrow().after().code().isEmpty());
        final var input = seq(op(NOT, RAX), op(NOT, RBX), op(NOP));
        final var rule = AsmSuperoptimizer.discover(input, 2000).orElseThrow();
        assertEquals(2, rule.after().code().size());
        assertTrue(AsmEmulator.compare(input, rule.after(), 0, 64).isEmpty());
    }

    @Test
    void rejectUnsupportedState() {
        assertThrows(IllegalArgumentException.class, () -> seq(op(RET)));
        assertThrows(IllegalArgumentException.class, () -> seq(op(ADD, EAX,
                new AsmMemory(AsmOperandSize.DWORD, RAX, 0))));
        assertThrows(IllegalArgumentException.class, () -> seq(op(DIV, EBX)));
    }
}

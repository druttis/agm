package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.*;

import static java.math.BigInteger.*;
import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmSimdEmulator.*;
import static org.dru.agm.asm.verification.AsmSimdEmulator.Outcome.*;
import static org.dru.agm.asm.verification.AsmSymbolic.Result.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmSimdVerificationTest {
    private static final BigInteger FULL = ONE.shiftLeft(128).subtract(ONE);

    private static AsmInstructionNode op(final AsmOpcode op, final AsmOperand... args) {
        return new AsmInstructionNode(op, args);
    }

    private static State state(final BigInteger a, final BigInteger b, final int csr, final AsmMemoryImage image) {
        final var xmm = new ArrayList<>(Collections.nCopies(16, ZERO));
        xmm.set(0, a);
        xmm.set(1, b);
        return new State(new AsmEmulator.State(Collections.nCopies(16, 0L), Map.of(), image, null), xmm, csr);
    }

    private static Execution execute(final AsmOpcode op, final BigInteger a, final BigInteger b, final int csr) {
        return run(program(op(op, XMM0, XMM1)), state(a, b, csr, AsmMemoryImage.ZERO));
    }

    @Test
    void scalarMovesAndArithmeticRespectUpperBits() {
        for (final var mode : AsmMode.values()) {
            final var target = new AsmTarget(mode, Set.of(AsmFeature.SSE2));
            for (final var move : List.of(MOVSS, MOVSD)) {
                final var size = move == MOVSS ? DWORD : QWORD;
                final var mem = new AsmMemory(size, mode == AsmMode.BITS64 ? RAX : BX, 0);
                final var p = program(op(move, XMM0, XMM1), op(move, XMM2, XMM0),
                        op(move, XMM1, mem), op(move == MOVSS ? ADDSS : ADDSD, XMM0, XMM1));
                final var upper = FULL.shiftRight(size.bits()).shiftLeft(size.bits());
                final var input = state(upper, ONE, DEFAULT_MXCSR, AsmMemoryImage.ZERO);
                final var result = run(new AsmProgramNode(target, p.symbols(), p.sections()), input);
                assertEquals(COMPLETE, result.outcome());
                assertEquals(upper.or(ONE), result.state().xmm().get(0));
                assertEquals(ZERO, result.state().xmm().get(1));
                assertEquals(ONE, result.state().xmm().get(2));
            }
        }
        assertEquals(FULL.shiftRight(64), execute(MOVQ, FULL, FULL, DEFAULT_MXCSR).state().xmm().getFirst());
    }

    @Test
    void packedIntegerWrapAndLaneSelection() {
        final var input = state(FULL, ONE, DEFAULT_MXCSR, AsmMemoryImage.ZERO);
        final var add = run(program(op(PADDB, XMM0, XMM1)), input);
        assertEquals(FULL.subtract(valueOf(255)), add.state().xmm().getFirst());
        final var mul = execute(PMULLW, FULL, valueOf(3), DEFAULT_MXCSR);
        assertEquals(valueOf(65533), mul.state().xmm().getFirst());
        final var a = new BigInteger("00000004000000030000000200000001", 16);
        final var b = new BigInteger("00000008000000070000000600000005", 16);
        final var mixed = run(program(op(SHUFPS, XMM0, XMM1, new AsmImmediate(27))),
                state(a, b, DEFAULT_MXCSR, AsmMemoryImage.ZERO));
        assertEquals(new BigInteger("00000005000000060000000300000004", 16), mixed.state().xmm().getFirst());
    }

    @Test
    void proveIntegerIdentitiesAndRefuteDifferentLaneWidths() {
        final var empty = program();
        for (final var pair : List.of(List.of(PADDB, PSUBB), List.of(PADDW, PSUBW), List.of(PADDD, PSUBD))) {
            final var p = program(op(pair.getFirst(), XMM0, XMM1), op(pair.getLast(), XMM0, XMM1));
            assertEquals(EQUIVALENT, AsmSimdSymbolic.verify(p, empty));
        }
        assertEquals(DIFFERENT, AsmSimdSymbolic.verify(program(op(PADDB, XMM0, XMM1)), program(op(PADDW, XMM0, XMM1))));
        assertEquals(DIFFERENT, AsmSimdSymbolic.verify(program(op(MOVSS, XMM0, XMM1)), program(op(MOVSD, XMM0, XMM1))));
        assertEquals(EQUIVALENT, AsmSimdSymbolic.verify(program(op(MOVD, XMM0, EAX), op(MOVD, EAX, XMM0)),
                program(op(MOVD, XMM0, EAX), op(MOVD, EAX, XMM0), op(MOVQ, XMM0, RAX))));
        assertEquals(DIFFERENT, AsmSimdSymbolic.verify(program(op(MOVD, XMM0, EAX), op(MOVD, EAX, XMM0)),
                program(op(MOVD, XMM0, EAX))));
        assertEquals(AsmSymbolic.Result.INCONCLUSIVE, AsmSimdSymbolic.verify(program(op(ADDPS, XMM0, XMM1)), empty));
    }

    @Test
    void proveActualRegisterRewrites() {
        for (final var shuffle : List.of(PSHUFD, SHUFPS, SHUFPD)) {
            final var reverse = op(shuffle, XMM0, XMM0, new AsmImmediate(shuffle == SHUFPD ? 1 : 27));
            final var p = program(reverse, reverse, op(MOVSD, XMM1, XMM0), op(MOVSD, XMM0, XMM1));
            final var optimized = AsmSimdOptimizer.optimize(p);
            assertNotSame(p, optimized);
            assertEquals(EQUIVALENT, AsmSimdSymbolic.verify(p, optimized));
            assertEquals(Comparison.MATCH, compare(p, optimized, State.random(137)));
        }
    }

    @Test
    void alignmentAndAtomicFaults() {
        final var mem = new AsmMemory(OWORD, RAX, 1);
        final var input = state(FULL, ONE, DEFAULT_MXCSR, AsmMemoryImage.ZERO);
        for (final var op : List.of(MOVAPS, MOVAPD, MOVDQA, ADDPD, PADDB)) {
            final var result = run(program(op(op, XMM0, mem)), input);
            assertEquals(ALIGNMENT_FAULT, result.outcome());
            assertEquals(input, result.state());
            assertEquals(new AsmMemoryImage.Fault(1, false), result.fault());
        }
        for (final var op : List.of(MOVUPS, MOVUPD, MOVDQU)) {
            final var result = run(program(op(op, mem, XMM0), op(op, XMM1, mem)), input);
            assertEquals(COMPLETE, result.outcome());
            assertEquals(FULL, result.state().xmm().get(1));
        }
        final var partial = state(FULL, ONE, DEFAULT_MXCSR, AsmMemoryImage.UNMAPPED.map(1, new byte[11], true, true));
        final var fault = run(program(op(MOVUPS, mem, XMM0)), partial);
        assertEquals(MEMORY_FAULT, fault.outcome());
        assertEquals(new AsmMemoryImage.Fault(12, true), fault.fault());
        assertEquals(partial, fault.state());
        assertEquals(ALIGNMENT_FAULT, run(program(op(MOVAPS, mem, XMM0)), partial).outcome());
    }

    @Test
    void roundingFlushAndStickyFlags() {
        final var one = valueOf(0x3f800000);
        final var halfUlp = valueOf(0x33800000);
        for (int rc = 0; rc < 4; rc++) {
            final int csr = DEFAULT_MXCSR | (rc << 13) | 4;
            final var add = execute(ADDSS, one, halfUlp, csr);
            assertEquals(rc == 2 ? one.add(ONE) : one, add.state().xmm().getFirst());
            assertEquals(csr | 32, add.state().mxcsr());
        }
        final var tiny = valueOf(0x800000);
        final var half = valueOf(0x3f000000);
        final var gradual = execute(MULSS, tiny, half, DEFAULT_MXCSR);
        assertEquals(tiny.shiftRight(1), gradual.state().xmm().getFirst());
        final var flushed = execute(MULSS, tiny, half, DEFAULT_MXCSR | 0x8000);
        assertEquals(ZERO, flushed.state().xmm().getFirst());
        assertEquals(48, flushed.state().mxcsr() & 63);
        final var belowOne = valueOf(0x3f7fffff);
        final var halfway = execute(MULSS, tiny, belowOne, DEFAULT_MXCSR);
        assertEquals(tiny, halfway.state().xmm().getFirst());
        assertEquals(48, halfway.state().mxcsr() & 63);
        assertEquals(ZERO, execute(MULSS, tiny, belowOne, DEFAULT_MXCSR | 0x8000).state().xmm().getFirst());
        final var near = execute(MULSS, tiny.add(ONE), belowOne.subtract(ONE), DEFAULT_MXCSR | 0x8000);
        assertEquals(tiny, near.state().xmm().getFirst());
        assertEquals(32, near.state().mxcsr() & 63);
        final var daz = execute(ADDSS, valueOf(0x80000001L), valueOf(0x80000000L), DEFAULT_MXCSR | 64);
        assertEquals(valueOf(0x80000000L), daz.state().xmm().getFirst());
        assertEquals(0, daz.state().mxcsr() & 63);
    }

    @Test
    void packedTrapPreservesAllLanesAndCompareFlags() {
        final var one = valueOf(0x3f800000);
        final var numerator = one.shiftLeft(32).or(one);
        final var divisor = one.shiftLeft(32);
        final var trap = execute(DIVPS, numerator, divisor, DEFAULT_MXCSR & ~512);
        assertEquals(SIMD_EXCEPTION, trap.outcome());
        assertEquals(numerator, trap.state().xmm().getFirst());
        assertEquals(5, trap.state().mxcsr() & 63);
        final var nan = valueOf(0x7fc00000);
        final var unordered = execute(UCOMISS, nan, one, DEFAULT_MXCSR);
        assertEquals(0, unordered.state().mxcsr() & 63);
        for (final var f : List.of(AsmEffects.Flag.CF, AsmEffects.Flag.PF, AsmEffects.Flag.ZF))
            assertTrue(unordered.state().cpu().flags().get(f));
        final var invalid = execute(COMISS, nan, one, DEFAULT_MXCSR & ~128);
        assertEquals(SIMD_EXCEPTION, invalid.outcome());
        assertTrue(invalid.state().cpu().flags().isEmpty());
    }
}

package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmFloat80.*;
import static org.dru.agm.asm.verification.AsmX87Emulator.Outcome.*;
import static org.dru.agm.asm.verification.AsmX87Symbolic.Observation.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmX87EmulatorTest {
    private static final int DEFAULT = 0x37f;
    private static final AsmMemory EXT = new AsmMemory(TWORD, RAX, 0);
    private static final AsmMemory SINGLE = new AsmMemory(DWORD, RAX, 16);

    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static AsmX87Emulator.Execution run(final int control, final AsmMemoryImage image,
                                                 final AsmNode... code) {
        final var input = new AsmEmulator.State(Collections.nCopies(16, 0L), Map.of(), image, null);
        return AsmX87Emulator.run(program(code), AsmX87Emulator.State.empty(control), input);
    }

    private static AsmMemoryImage image(final AsmFloat80 value) {
        return AsmMemoryImage.ZERO.store(0, 8, value.significand()).store(8, 2, value.signExponent());
    }

    @Test
    void testZeroStatusAndExceptions() {
        final var test = op(FTST);
        final var load = op(FLD, EXT);
        for (final var value : List.of(ZERO, ZERO.negate(), ONE, ONE.negate(), fromDouble(Double.POSITIVE_INFINITY),
                fromDouble(Double.NEGATIVE_INFINITY), INDEFINITE, new AsmFloat80(2, 1), new AsmFloat80(0, 1))) {
            final var result = run(DEFAULT, image(value), load, test);
            assertEquals(COMPLETE, result.outcome());
            assertEquals(value, result.fpu().st(0).orElseThrow());
            assertEquals(7, result.fpu().top());
            final int expected = value.nan() || value.unsupported() ? 0x4501
                    : value.zero() ? 0x4000 : value.subnormal() ? 2 : value.negative() ? 0x100 : 0;
            assertEquals(expected, result.fpu().status() & 0x4703);
        }
        assertEquals(EXCEPTION, run(DEFAULT & ~INVALID, image(INDEFINITE), load, test).outcome());
        assertEquals(EXCEPTION, run(DEFAULT & ~DENORMAL, image(new AsmFloat80(0, 1)), load, test).outcome());
        assertEquals(0x4541, run(DEFAULT, AsmMemoryImage.ZERO, test).fpu().status());
        assertEquals(AsmSymbolic.Result.EQUIVALENT, AsmX87Symbolic.verify(program(test, test), program(test), 1, STATUS));
        assertEquals(AsmSymbolic.Result.DIFFERENT, AsmX87Symbolic.verify(program(test), program(), 1, STATUS));
        assertEquals(AsmSymbolic.Result.DIFFERENT, AsmX87Symbolic.verify(
                program(test, op(FLDZ), test), program(op(FLDZ), test), 1, STATUS));
        assertEquals(AsmSymbolic.Result.EQUIVALENT, AsmX87Symbolic.verify(program(test), program(), 1, IGNORE_STATUS));
        assertEquals(AsmSymbolic.Result.INCONCLUSIVE, AsmX87Symbolic.verify(program(test), program(test), 0, STATUS));
    }

    @Test
    void physicalTagsAndStackFaults() {
        final var state = run(DEFAULT, image(new AsmFloat80(0, 1)), op(FLD1), op(FLDZ), op(FLD, EXT)).fpu();
        assertEquals(5, state.top());
        assertEquals(0x1bff, state.tagWord());
        assertEquals(ONE, state.st(2).orElseThrow());
        final var pushes = Collections.nCopies(9, op(FLD1)).toArray(AsmNode[]::new);
        final var masked = run(DEFAULT, AsmMemoryImage.ZERO, pushes);
        assertEquals(COMPLETE, masked.outcome());
        assertEquals(INDEFINITE, masked.fpu().st(0).orElseThrow());
        assertEquals(0x241, masked.fpu().status() & 0x241);
        final var trap = run(DEFAULT & ~INVALID, AsmMemoryImage.ZERO, pushes);
        assertEquals(EXCEPTION, trap.outcome());
        assertEquals(8, trap.completed());
        assertEquals(0, trap.fpu().top());
        final var empty = run(DEFAULT & ~INVALID, AsmMemoryImage.ZERO, op(FSTP, ST0));
        assertEquals(0x80c1, empty.fpu().status());
    }

    @Test
    void precisionAndHalfwayRounding() {
        for (final int bits : List.of(24, 53, 64)) {
            final int pc = bits == 24 ? 0x7f : bits == 53 ? 0x27f : DEFAULT;
            final var half = new AsmFloat80(16383 - bits, Long.MIN_VALUE);
            for (int rc = 0; rc < 4; rc++) {
                final var result = run(pc | rc << 10, image(half), op(FLD1), op(FLD, EXT), op(FADDP, ST1, ST0));
                assertEquals(COMPLETE, result.outcome());
                assertEquals(new AsmFloat80(16383, Long.MIN_VALUE + (rc == 2 ? 1L << (64 - bits) : 0)),
                        result.fpu().st(0).orElseThrow());
                assertEquals(INEXACT | (rc == 2 ? 512 : 0), result.fpu().status() & 0x23f);
            }
        }
        final var tie = run(0x7f, image(new AsmFloat80(16383, Long.MIN_VALUE + (3L << 39))),
                op(FLD, EXT), op(FLDZ), op(FADDP, ST1, ST0));
        assertEquals(Long.MIN_VALUE + (2L << 40), tie.fpu().st(0).orElseThrow().significand());
    }

    @Test
    void doNotEraseIntermediateRounding() {
        final var extra = new AsmFloat80(16383, Long.MIN_VALUE + 1);
        final var direct = run(DEFAULT, image(extra), op(FLD, EXT), op(FLD1), op(FSUBP, ST1, ST0));
        assertEquals(new AsmFloat80(16383 - 63, Long.MIN_VALUE), direct.fpu().st(0).orElseThrow());
        final var rounded = run(DEFAULT, image(extra), op(FLD, EXT), op(FSTP, SINGLE), op(FLD, SINGLE),
                op(FLD1), op(FSUBP, ST1, ST0));
        assertEquals(ZERO, rounded.fpu().st(0).orElseThrow());
        assertEquals(INEXACT, rounded.fpu().status() & 63);
    }

    @Test
    void signedZerosNaNsAndDivision() {
        final var cancel = run(DEFAULT | 0x400, AsmMemoryImage.ZERO, op(FLD1), op(FLD1), op(FSUBP, ST1, ST0));
        assertEquals(ZERO.negate(), cancel.fpu().st(0).orElseThrow());
        final var div = new AsmNode[]{op(FLD1), op(FLDZ), op(FCHS), op(FDIVP, ST1, ST0)};
        final var masked = run(DEFAULT, AsmMemoryImage.ZERO, div);
        assertEquals(fromDouble(Double.NEGATIVE_INFINITY), masked.fpu().st(0).orElseThrow());
        assertEquals(DIV_ZERO, masked.fpu().status() & 63);
        final var unmasked = run(DEFAULT & ~DIV_ZERO, AsmMemoryImage.ZERO, div);
        assertEquals(EXCEPTION, unmasked.outcome());
        assertEquals(6, unmasked.fpu().top());
        assertEquals(ONE, unmasked.fpu().st(1).orElseThrow());
        final var invalid = run(DEFAULT, AsmMemoryImage.ZERO, op(FLDZ), op(FLDZ), op(FDIVP, ST1, ST0));
        assertEquals(INDEFINITE, invalid.fpu().st(0).orElseThrow());
        assertEquals(INVALID, invalid.fpu().status() & 63);
        final var snan = new AsmFloat80(32767, Long.MIN_VALUE + 42);
        final var quiet = run(DEFAULT, image(snan), op(FLD, EXT), op(FLD1), op(FMULP, ST1, ST0));
        assertEquals(snan.quiet(), quiet.fpu().st(0).orElseThrow());
        assertEquals(INVALID, quiet.fpu().status() & 63);
    }

    @Test
    void narrowSubnormalsAndExceptions() {
        final var min = AsmMemoryImage.ZERO.store(16, 4, 1);
        final var loaded = run(DEFAULT & ~DENORMAL, min, op(FLD, SINGLE));
        assertEquals(EXCEPTION, loaded.outcome());
        assertEquals(fromDouble(Float.MIN_VALUE), loaded.fpu().st(0).orElseThrow());
        final var tiny = run(DEFAULT, image(new AsmFloat80(0, 1)), op(FLD, EXT), op(FSTP, SINGLE));
        assertEquals(UNDERFLOW | INEXACT, tiny.fpu().status() & 63);
        assertEquals(0, tiny.memory().load(16, 4));
        final var huge = image(fromDouble(Double.MAX_VALUE));
        final var overflow = run(DEFAULT & ~OVERFLOW, huge, op(FLD, EXT), op(FSTP, SINGLE));
        assertEquals(EXCEPTION, overflow.outcome());
        assertEquals(7, overflow.fpu().top());
        assertEquals(0, overflow.memory().load(16, 4));
        final var precision = run(DEFAULT & ~INEXACT, image(fromDouble(0.1)), op(FLD, EXT), op(FSTP, SINGLE));
        assertEquals(EXCEPTION, precision.outcome());
        assertEquals(0, precision.fpu().top());
        assertEquals(Float.floatToRawIntBits(0.1f), precision.memory().load(16, 4));
    }

    @Test
    void integerConversionsUseSignedRangeAndExplicitRounding() {
        final var word = new AsmMemory(WORD, RAX, 16);
        final var source = AsmMemoryImage.ZERO.store(16, 2, -32768);
        final var minimum = run(DEFAULT, source, op(FILD, word), op(FISTP, word));
        assertEquals(0, minimum.fpu().status());
        assertEquals(source, minimum.memory());
        final var overflow = run(DEFAULT, image(fromLong(32768)), op(FLD, EXT), op(FISTP, word));
        assertEquals(INVALID, overflow.fpu().status());
        assertEquals(32768, overflow.memory().load(16, 2));
        for (int rc = 0; rc < 4; rc++) {
            final var r = run(DEFAULT | rc << 10, image(fromDouble(-2.5)), op(FLD, EXT), op(FISTP, word));
            assertEquals(rc == 1 ? -3 : -2, (short) r.memory().load(16, 2));
            assertEquals(INEXACT, r.fpu().status() & 63);
        }
    }

    @Test
    void memoryFaultLeavesSourceAndNoPartialWrite() {
        final var image = AsmMemoryImage.UNMAPPED.map(0, new byte[8], true, true);
        final var result = run(DEFAULT, image, op(FLD1), op(FSTP, EXT));
        assertEquals(MEMORY_FAULT, result.outcome());
        assertEquals(new AsmMemoryImage.Fault(8, true), result.fault());
        assertEquals(image, result.memory());
        assertEquals(ONE, result.fpu().st(0).orElseThrow());
    }

    @Test
    void symbolicChecksRespectObservationAndUnsupportedOperations() {
        final var swap = op(FXCH, ST1);
        final var raw = program(swap, swap, op(FLD, ST0), op(FSTP, ST0));
        final var optimized = AsmOptimizer.optimizeX87(raw, 2);
        assertEquals(AsmSymbolic.Result.EQUIVALENT, AsmX87Symbolic.verify(raw, optimized, 2, IGNORE_STATUS));
        assertEquals(AsmSymbolic.Result.DIFFERENT, AsmX87Symbolic.verify(raw, optimized, 2, STATUS));
        assertEquals(AsmSymbolic.Result.DIFFERENT, AsmX87Symbolic.verify(program(swap), optimized, 2, IGNORE_STATUS));
        final var store = program(op(FST, SINGLE), op(FSTP, ST0));
        assertEquals(AsmSymbolic.Result.EQUIVALENT,
                AsmX87Symbolic.verify(store, AsmOptimizer.optimizeX87(store, 1), 1, IGNORE_STATUS));
        assertEquals(AsmSymbolic.Result.EQUIVALENT, AsmX87Symbolic.verify(
                program(op(FCHS), op(FABS)), program(op(FABS)), 1, STATUS));
        for (final var unsupported : List.of(program(op(FADD, ST0, ST1)), program(op(FSIN)),
                program(op(FLD, EXT)), program(op(FXCH, ST2))))
            assertEquals(AsmSymbolic.Result.INCONCLUSIVE,
                    AsmX87Symbolic.verify(unsupported, unsupported, 2, IGNORE_STATUS));
        assertEquals(INCONCLUSIVE, run(DEFAULT, AsmMemoryImage.ZERO, op(FLD1), op(FSIN)).outcome());
    }
}

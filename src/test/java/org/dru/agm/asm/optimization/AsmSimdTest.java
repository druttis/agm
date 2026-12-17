package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.verification.AsmSimdEmulator.Comparison;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.dru.agm.asm.analysis.Programs.program;

class AsmSimdTest {
    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static List<AsmOpcode> codes(final AsmProgramNode p) {
        return AsmControlFlow.build(p).sites().stream().map(s -> s.node().opcode()).toList();
    }

    @Test
    void partialWritesPreserveUpperDefinitions() {
        final var p = program(op(MOVAPS, XMM0, XMM1), op(MOVSS, XMM0, XMM2),
                op(PSHUFD, XMM3, XMM0, new AsmImmediate(255)),
                op(PSHUFD, XMM4, XMM0, new AsmImmediate(0)));
        final var defs = AsmDefUse.analyze(AsmControlFlow.build(p)).definitionsOf();
        assertEquals(Set.of(0), defs.get(2));
        assertEquals(Set.of(1), defs.get(3));
        assertEquals(255, AsmSimdAccess.analyze(op(MOVSD, XMM0, XMM1), p.target()).writes().get(XMM0));
        assertEquals(65535, AsmSimdAccess.analyze(op(MOVSS, XMM0,
                new AsmMemory(AsmOperandSize.DWORD, RAX, 0)), p.target()).writes().get(XMM0));
    }

    @Test
    void composeAndRemoveOnlyRedundantTransfers() {
        final var reverse = op(PSHUFD, XMM0, XMM0, new AsmImmediate(27));
        final var p = program(reverse, reverse, op(SHUFPS, XMM0, XMM1, new AsmImmediate(228)),
                op(PSHUFD, XMM1, XMM0, new AsmImmediate(228)));
        assertEquals(List.of(SHUFPS, MOVDQA), codes(AsmSimdOptimizer.optimize(p)));
        assertEquals(List.of(MOVSS, MOVSD), codes(AsmSimdOptimizer.optimize(program(
                op(MOVSS, XMM0, XMM1), op(MOVSS, XMM1, XMM0), op(MOVSD, XMM1, XMM0)))));
    }

    private static AsmProgramNode rows(final boolean single, final boolean aligned,
                                       final boolean twoLoads, final int output) {
        return rows(single, aligned, twoLoads, output, single ? ADDSS : ADDSD);
    }

    private static AsmProgramNode rows(final boolean single, final boolean aligned,
                                       final boolean twoLoads, final int output, final AsmOpcode arithmetic) {
        final var nodes = new ArrayList<AsmNode>();
        if (aligned)
            nodes.add(op(AND, RAX, new AsmImmediate(-16)));
        final var size = single ? AsmOperandSize.DWORD : AsmOperandSize.QWORD;
        final var mov = single ? MOVSS : MOVSD;
        for (int i = 0; i < 16; i += size.bytes()) {
            nodes.add(op(mov, XMM0, new AsmMemory(size, RAX, i)));
            final var rhs = new AsmMemory(size, RAX, 16 + i);
            if (twoLoads)
                nodes.add(op(mov, XMM1, rhs));
            nodes.add(op(arithmetic, XMM0, twoLoads ? XMM1 : rhs));
            nodes.add(op(mov, new AsmMemory(size, RAX, output + i), XMM0));
        }
        return program(nodes.toArray(AsmNode[]::new));
    }

    @Test
    void packAndRestoreScalarRegisters() {
        final var p = rows(true, false, true, 32);
        assertFalse(codes(AsmOptimizer.optimize(p)).contains(ADDPS));
        final var result = AsmOptimizer.vectorize(p);
        assertEquals(List.of(MOVUPS, MOVUPS, ADDPS, MOVSS, MOVUPS, MOVSS), codes(result));
        assertSame(result, AsmOptimizer.vectorize(result));
    }

    @Test
    void requireAlignmentForPackedMemoryArithmetic() {
        final var p = rows(false, false, false, 32);
        assertSame(p, AsmVectorizer.vectorize(p));
        assertEquals(List.of(AND, MOVAPD, ADDPD, MOVAPD, MOVSD),
                codes(AsmVectorizer.vectorize(rows(false, true, false, 32))));
    }

    @Test
    void rejectLoopCarriedDependency() {
        final var p = rows(true, true, true, 4);
        assertSame(p, AsmVectorizer.vectorize(p));
    }

    @Test
    void compareVectorizedOutputRegistersAndExceptions() {
        for (final var arithmetic : List.of(ADDSS, SUBSS, MULSS, DIVSS, MINSS, MAXSS,
                ADDSD, SUBSD, MULSD, DIVSD, MINSD, MAXSD)) {
            final boolean single = switch (arithmetic) {
                case ADDSS, SUBSS, MULSS, DIVSS, MINSS, MAXSS -> true;
                default -> false;
            };
            for (final boolean twoLoads : List.of(true, false)) {
                final var original = rows(single, !twoLoads, twoLoads, 32, arithmetic);
                final var packed = AsmOptimizer.vectorize(original);
                assertNotSame(original, packed);
                assertSame(packed, AsmOptimizer.vectorize(packed));
                for (int seed = 0; seed < 16; seed++) {
                    final var state = AsmSimdEmulator.State.random(seed);
                    final int csr = AsmSimdEmulator.DEFAULT_MXCSR | (seed & 7) << 13 | (seed & 8) << 3;
                    final var input = new AsmSimdEmulator.State(state.cpu(), state.xmm(), csr);
                    assertEquals(AsmSimdEmulator.Outcome.COMPLETE, AsmSimdEmulator.run(original, input).outcome());
                    assertEquals(Comparison.MATCH, AsmSimdEmulator.compare(original, packed, input),
                            arithmetic + " seed " + seed);
                }
            }
        }
    }

    @Test
    void overlapMakesTheNextScalarReadDependOnThePreviousStore() {
        final var original = rows(true, false, true, 4);
        assertSame(original, AsmOptimizer.vectorize(original));
        final var unsafe = program(op(MOVUPS, XMM0, new AsmMemory(AsmOperandSize.OWORD, RAX, 0)),
                op(MOVUPS, XMM1, new AsmMemory(AsmOperandSize.OWORD, RAX, 16)), op(ADDPS, XMM0, XMM1),
                op(MOVSS, XMM1, new AsmMemory(AsmOperandSize.DWORD, RAX, 28)),
                op(MOVUPS, new AsmMemory(AsmOperandSize.OWORD, RAX, 4), XMM0),
                op(MOVSS, XMM0, new AsmMemory(AsmOperandSize.DWORD, RAX, 16)));
        final var memory = AsmMemoryImage.ZERO.map(0, new byte[]{0, 0, (byte) 128, 63}, true, true);
        final var cpu = new AsmEmulator.State(Collections.nCopies(16, 0L), Map.of(), memory, null);
        final var input = new AsmSimdEmulator.State(cpu, AsmSimdEmulator.State.random(42).xmm(),
                AsmSimdEmulator.DEFAULT_MXCSR);
        assertEquals(Comparison.DIFFERENT, AsmSimdEmulator.compare(original, unsafe, input));
        assertEquals(63, AsmSimdEmulator.run(original, input).state().cpu().memory().at(11).value());
        assertEquals(0, AsmSimdEmulator.run(unsafe, input).state().cpu().memory().at(11).value());
    }
}

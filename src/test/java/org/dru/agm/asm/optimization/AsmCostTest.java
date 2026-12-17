package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.module.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.dru.agm.asm.optimization.AsmOptimizationGoal.*;
import static org.dru.agm.asm.optimization.AsmProcessor.*;

class AsmCostTest {
    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static AsmProgramNode chain() {
        return program(op(IMUL, RAX, RBX), op(MOV, RCX, RAX), op(MOV, RDX, R8), op(NOT, RDX), op(RET));
    }

    @Test
    void rejectCheaperCandidateWithReplayedCounterexample() {
        final var original = program(op(MOV, EAX, EAX), op(RET));
        final var candidate = program(op(RET));
        final var trial = AsmOptimizationSearch.Trial.evaluate(1, "unsafe-deletion", original, candidate,
                new AsmOptimizationSearch.Cost(1, 1), new AsmOptimizationSearch.Cost(3, 2),
                SIZE, new AsmFlow.Limits(2, 1));
        assertFalse(trial.accepted());
        assertEquals(AsmVerification.Verdict.COUNTEREXAMPLE, trial.verification().verdict());
        assertTrue(trial.regression(42).replay().difference().isPresent());
    }

    @Test
    void scheduleIndependentWorkDuringMultiply() {
        final var p = chain();
        final var result = AsmScheduler.schedule(p, SKYLAKE);
        assertTrue(AsmScheduler.estimate(result, SKYLAKE) < AsmScheduler.estimate(p, SKYLAKE));
        final var nodes = AsmControlFlow.build(result).sites();
        assertEquals(RDX, nodes.get(1).node().operands().getFirst());
        assertEquals(RCX, nodes.get(3).node().operands().getFirst());
        assertEquals(1.0, SKYLAKE.timing(nodes.getFirst()).reciprocalThroughput());
        assertEquals(1.0 / 3, ZEN5.timing(nodes.getFirst()).reciprocalThroughput());
    }

    @Test
    void multiplyResourcesLimitIndependentOperations() {
        final var p = program(op(IMUL, RAX, RBX), op(IMUL, RCX, RDX), op(IMUL, R8, R9));
        assertEquals(5, AsmScheduler.estimate(p, SKYLAKE));
        assertEquals(3, AsmScheduler.estimate(p, ZEN5));
    }

    @Test
    void trackTripCountAcrossHoistedMove() {
        final var label = new AsmSymbol("repeat", AsmBinding.LOCAL);
        final var p = program(op(MOV, ECX, new AsmImmediate(100)), new AsmLabelNode(label),
                op(MOV, EDX, EBX), op(ADD, EAX, EDX), op(DEC, ECX),
                op(JNZ, new AsmSymbolReference(label)), op(RET));
        final var moved = AsmOptimizer.optimizeLoops(p);
        assertNotSame(p, moved);
        assertTrue(AsmScheduler.estimate(moved, SKYLAKE) >= 200);
    }

    @Test
    @Tag("native")
    void measureOperandSizePrefixesInAllModes() {
        final var p = program(op(MOV, EAX, EBX), op(RET));
        for (final var mode : AsmMode.values()) {
            final var typed = new AsmProgramNode(new AsmTarget(mode, Set.of()), p.symbols(), p.sections());
            final var sizes = AsmInstructionSize.measure(typed, AsmNasmFormat.BIN);
            assertEquals(List.of(mode == AsmMode.BITS16 ? 3 : 2, 1), sizes.lengths());
            assertEquals(sizes.bytes(), sizes.lengths().stream().mapToInt(Integer::intValue).sum());
        }
    }

    @Test
    void respectAliasesFlagsAndMemory() {
        final var p = program(op(MOV, AL, BL), op(IMUL, RAX, RCX),
                op(MOV, RDX, new AsmMemory(AsmOperandSize.QWORD, RAX, 0)),
                op(ADD, R8, R9), op(IMUL, R10, R11), op(RET));
        assertSame(p, AsmScheduler.schedule(p, ZEN5));
    }

    @Test
    @Tag("native")
    void listingMatchesBinaryAndCoff() {
        final var p = program(op(MOV, RAX, new AsmImmediate(0x1234567887654321L)),
                op(ADD, EAX, new AsmImmediate(1)), op(RET));
        for (final var format : List.of(AsmNasmFormat.BIN, AsmNasmFormat.WIN64)) {
            final var size = AsmInstructionSize.measure(p, format);
            assertEquals(List.of(10, 3, 1), size.lengths());
            assertEquals(size.bytes(), size.lengths().stream().mapToInt(Integer::intValue).sum());
        }
    }

    @Test
    @Tag("native")
    void chooseByGoalAndStopAtFixedPoint() {
        final var p = chain();
        final var format = AsmNasmFormat.WIN64;
        assertSame(p, AsmOptimizer.optimize(p, SIZE, SKYLAKE, format));
        for (final var goal : List.of(SPEED, BALANCED)) {
            final var result = AsmOptimizationSearch.search(p, goal, SKYLAKE, format, 5);
            assertTrue(result.selected().score(goal) < result.original().score(goal));
            assertEquals(2, result.rounds());
            assertTrue(result.evaluated() >= 2);
        }
    }

    @Test
    @Tag("native")
    void speedPrefersSmallerCodeAtEqualLatency() {
        final var p = program(op(MOV, RAX, RAX), op(MOV, ECX, EDX), op(RET));
        final var result = AsmOptimizationSearch.search(p, SPEED, SKYLAKE, AsmNasmFormat.BIN, 2);
        assertEquals(result.original().cycles(), result.selected().cycles());
        assertTrue(result.selected().bytes() < result.original().bytes());
    }

    @Test
    @Tag("native")
    void unrollingTradesBytesForCycles() {
        final var label = new AsmSymbol("again", AsmBinding.LOCAL);
        final var p = program(op(MOV, ECX, new AsmImmediate(3)), new AsmLabelNode(label),
                op(ADD, EAX, ECX), op(SUB, ECX, new AsmImmediate(1)),
                op(JNZ, new AsmSymbolReference(label)), op(RET));
        final var small = AsmOptimizationSearch.search(p, SIZE, ZEN5, AsmNasmFormat.BIN, 4);
        final var fast = AsmOptimizationSearch.search(p, SPEED, ZEN5, AsmNasmFormat.BIN, 4);
        assertTrue(small.selected().bytes() <= small.original().bytes());
        assertTrue(fast.selected().cycles() < fast.original().cycles());
        assertTrue(fast.selected().bytes() > small.selected().bytes());
        final var verified = AsmOptimizationSearch.searchVerified(p, SPEED, ZEN5, AsmNasmFormat.BIN,
                4, new AsmFlow.Limits(16, 1));
        assertEquals(fast.selected(), verified.search().selected());
        assertTrue(verified.trials().stream().anyMatch(t -> t.accepted() && t.pass().equals("optimizeLoops")));
    }
}

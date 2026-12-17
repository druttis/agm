package org.dru.agm.asm.optimization;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.verification.*;
import static org.dru.agm.asm.verification.AsmSymbolic.Result.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import org.dru.agm.asm.analysis.*;
import org.junit.jupiter.api.Test;
import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmLoopOptimizerTest {
    private static final AsmSymbol A = new AsmSymbol("first", AsmBinding.LOCAL);
    private static final AsmSymbol B = new AsmSymbol("second", AsmBinding.LOCAL);
    private static final AsmInstructionNode STEP = op(SUB, ECX, new AsmImmediate(1));
    private static final AsmInstructionNode ADDEND = op(ADD, EAX, ECX);

    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static AsmInstructionNode init(final int n) {
        return op(MOV, ECX, new AsmImmediate(n));
    }

    private static AsmInstructionNode jump(final AsmSymbol label) {
        return op(JNZ, new AsmSymbolReference(label));
    }

    private static AsmProgramNode loop(final int count, final AsmNode... body) {
        final var nodes = new ArrayList<AsmNode>();
        nodes.add(init(count));
        nodes.add(new AsmLabelNode(A));
        nodes.addAll(List.of(body));
        nodes.add(STEP);
        nodes.add(jump(A));
        nodes.add(op(RET));
        return program(nodes.toArray(AsmNode[]::new));
    }

    private static void verifyRewrite(final AsmProgramNode original) {
        final var optimized = AsmOptimizer.optimizeLoops(original);
        assertNotSame(original, optimized);
        final var a = new AsmFlow(original);
        final var b = new AsmFlow(optimized);
        final var limits = new AsmFlow.Limits(128, 2);
        assertEquals(EQUIVALENT, AsmSymbolic.verify(a, b, limits));
        for (int seed = 0; seed < 4; seed++) {
            final var input = AsmEmulator.State.random(seed);
            final var expected = AsmEmulator.run(a, input, limits);
            final var actual = AsmEmulator.run(b, input, limits);
            assertEquals("#ret", expected.exit());
            assertEquals(expected.exit(), actual.exit());
            assertEquals(expected.state(), actual.state());
        }
    }

    @Test
    void verifyCountdownBoundaries() {
        for (final var counter : List.of(CL, CX, ECX, RCX))
            for (final int count : List.of(1, 4))
                verifyRewrite(program(op(MOV, counter, new AsmImmediate(count)), new AsmLabelNode(A),
                        op(INC, EAX), op(SUB, counter, new AsmImmediate(1)), jump(A), op(RET)));
        final var zero = new AsmFlow(loop(0, ADDEND));
        final var limits = new AsmFlow.Limits(128, 2);
        assertEquals(INCONCLUSIVE, AsmSymbolic.verify(zero, zero, limits));
        assertTrue(AsmEmulator.run(zero, AsmEmulator.State.random(1), limits).inconclusive());
    }

    private static List<AsmOpcode> codes(final AsmProgramNode p) {
        verifyRewrite(p);
        return AsmControlFlow.build(AsmOptimizer.optimizeLoops(p)).sites().stream()
                .map(s -> s.node().opcode()).toList();
    }

    @Test
    void inductionAndUnroll() {
        final var p = loop(3, op(ADD, EDX, new AsmImmediate(7)));
        final var facts = AsmInduction.analyze(AsmControlFlow.build(p));
        assertTrue(facts.contains(new AsmInduction(1, 1, EDX, 7)));
        assertTrue(facts.contains(new AsmInduction(1, 2, ECX, -1)));
        assertEquals(List.of(MOV, ADD, SUB, ADD, SUB, ADD, SUB, RET), codes(p));
        assertTrue(AsmOptimizer.optimizeLoops(p).symbols().symbols().isEmpty());
    }

    @Test
    void moveInvariantBeforeHeader() {
        final var p = loop(9, op(MOV, EDX, EBX), ADDEND);
        verifyRewrite(p);
        assertEquals(2, AsmControlFlow.build(AsmOptimizer.optimizeLoops(p)).labels().get(A));
        final var changing = loop(9, op(MOV, EDX, EAX), ADDEND);
        assertSame(changing, AsmOptimizer.optimizeLoops(changing));
    }

    @Test
    void replaceProductWithStride() {
        final var p = loop(9, op(IMUL, EDX, ECX, new AsmImmediate(7)), op(ADD, EAX, EDX));
        assertEquals(List.of(MOV, IMUL, ADD, SUB, ADD, SUB, JNZ, RET), codes(p));
        assertEquals(3, AsmControlFlow.build(AsmOptimizer.optimizeLoops(p)).labels().get(A));
    }

    private static AsmProgramNode pair(final AsmInstructionNode second) {
        return program(init(8), new AsmLabelNode(A), ADDEND, STEP, jump(A),
                init(8), new AsmLabelNode(B), second, STEP, jump(B), op(RET));
    }

    @Test
    void fuseOnlyIndependentLoops() {
        assertEquals(List.of(MOV, ADD, ADD, SUB, JNZ, RET), codes(pair(op(ADD, EDX, ECX))));
        final var dependent = pair(op(ADD, DL, AL));
        assertEquals(DIFFERENT, AsmSymbolic.verify(new AsmFlow(dependent),
                new AsmFlow(loop(8, ADDEND, op(ADD, DL, AL))), new AsmFlow.Limits(128, 1)));
        assertSame(dependent, AsmOptimizer.optimizeLoops(dependent));
    }

    @Test
    void unswitchOnlyInvariantTest() {
        final var test = op(TEST, EDX, EDX);
        final var skip = op(JZ, new AsmSymbolReference(B));
        final var p = loop(8, test, skip, ADDEND, new AsmLabelNode(B), op(INC, EBX));
        assertEquals(List.of(MOV, TEST, JZ, ADD, INC, SUB, JNZ, JMP, INC, SUB, JNZ, RET), codes(p));
        final var changing = loop(8, test, skip, op(INC, DL), new AsmLabelNode(B), ADDEND);
        assertSame(changing, AsmOptimizer.optimizeLoops(changing));
    }

    @Test
    void protectAdditionalEntriesAndCounterAliases() {
        final var p = program(op(JZ, new AsmSymbolReference(A)), init(2), new AsmLabelNode(A),
                ADDEND, STEP, jump(A), op(RET));
        for (final var unsafe : List.of(p, loop(0, ADDEND), loop(2, op(INC, CL)),
                loop(3, op(MOV, EAX, new AsmMemory(AsmOperandSize.DWORD, RAX, 0)))))
            assertSame(unsafe, AsmOptimizer.optimizeLoops(unsafe));
    }
}

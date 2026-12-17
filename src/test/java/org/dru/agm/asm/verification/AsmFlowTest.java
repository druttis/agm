package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmSymbolic.Result.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmFlowTest {
    private static final AsmSymbol A = new AsmSymbol("a", AsmBinding.LOCAL);
    private static final AsmSymbol B = new AsmSymbol("b", AsmBinding.LOCAL);
    private static final AsmFlow.Limits LIMITS = new AsmFlow.Limits(8, 2);

    private static AsmInstructionNode jump(final AsmOpcode op, final AsmSymbol label) {
        return new AsmInstructionNode(op, new AsmSymbolReference(label));
    }

    private static AsmFlow branch(final AsmOpcode op, final AsmSymbol label, final String name) {
        return new AsmFlow(program(jump(op, label), new AsmInstructionNode(RET),
                new AsmLabelNode(label)), Map.of(label, name));
    }

    @Test
    void compareLogicalExitsAndPathLimits() {
        final var a = branch(JZ, A, "done");
        final var b = branch(JE, B, "done");
        assertEquals(EQUIVALENT, AsmSymbolic.verify(a, b, LIMITS));
        assertEquals(DIFFERENT, AsmSymbolic.verify(a, branch(JZ, B, "retry"), LIMITS));
        assertEquals(DIFFERENT, AsmSymbolic.verify(a, branch(JNZ, B, "done"), LIMITS));
        assertEquals(INCONCLUSIVE, AsmSymbolic.verify(a, b, new AsmFlow.Limits(8, 1)));
    }

    @Test
    void pruneContradictoryBranchBeforeFollowingBackEdge() {
        final var a = new AsmFlow(program(jump(JG, B), new AsmLabelNode(A), jump(JG, A),
                new AsmLabelNode(B)));
        assertEquals(EQUIVALENT, AsmSymbolic.verify(a, new AsmFlow(program()), LIMITS));
        final var spin = new AsmFlow(program(new AsmLabelNode(A), jump(JMP, A)));
        assertEquals(INCONCLUSIVE, AsmSymbolic.verify(spin, spin, LIMITS));
    }

    @Test
    void conditionalMemoryFaultCountsAsAnExit() {
        final var load = new AsmInstructionNode(MOV, EAX, new AsmMemory(AsmOperandSize.DWORD, RBX, 0));
        final var flow = new AsmFlow(program(jump(JZ, A), load, new AsmLabelNode(A)));
        assertEquals(INCONCLUSIVE, AsmSymbolic.verify(flow, flow, LIMITS));
        assertEquals(EQUIVALENT, AsmSymbolic.verify(flow, flow, new AsmFlow.Limits(2, 3)));
        final var input = new AsmEmulator.State(Collections.nCopies(16, 0L),
                Map.of(AsmEffects.Flag.ZF, false), AsmMemoryImage.UNMAPPED, null);
        final var result = AsmEmulator.run(flow, input, LIMITS);
        assertEquals("#fault", result.exit());
        assertEquals(new AsmMemoryImage.Fault(0, false), result.state().fault());
    }

    @Test
    void countdownInEachMode() {
        final var p = program(new AsmInstructionNode(MOV, CX, new AsmImmediate(2)), new AsmLabelNode(A),
                new AsmInstructionNode(DEC, CX), jump(JNZ, A));
        for (final var mode : AsmMode.values()) {
            final var target = new AsmTarget(mode, Set.of());
            final var flow = new AsmFlow(new AsmProgramNode(target, p.symbols(), p.sections()));
            final var exact = new AsmFlow.Limits(5, 1);
            assertEquals(EQUIVALENT, AsmSymbolic.verify(flow, flow, exact));
            assertEquals("#end", AsmEmulator.run(flow, AsmEmulator.State.random(3), exact).exit());
            assertEquals(INCONCLUSIVE, AsmSymbolic.verify(flow, flow, new AsmFlow.Limits(4, 1)));
        }
    }

    @Test
    void compareStateOnEachPath() {
        final var a = new AsmFlow(program(jump(JB, A), new AsmInstructionNode(INC, EAX), new AsmLabelNode(A)));
        assertEquals(DIFFERENT, AsmSymbolic.verify(a, new AsmFlow(program()), LIMITS));
        final var undef = new AsmFlow(program(new AsmInstructionNode(IMUL, EAX, ECX, new AsmImmediate(3)),
                jump(JZ, A), new AsmLabelNode(A)));
        assertEquals(INCONCLUSIVE, AsmSymbolic.verify(undef, undef, LIMITS));
        assertTrue(AsmEmulator.run(undef, AsmEmulator.State.random(42), LIMITS).inconclusive());
    }
}

package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmX87StackTest {
    private final AsmInstructionNode push = new AsmInstructionNode(FLD1);
    private final AsmInstructionNode swap = new AsmInstructionNode(FXCH, ST1);

    private AsmX87Stack analyze(final int depth, final AsmNode... nodes) {
        return AsmX87Stack.analyze(AsmControlFlow.build(Programs.program(nodes)), depth);
    }

    @Test
    void stackOrderAndPoppingArithmetic() {
        final var states = analyze(0, push, push, swap, new AsmInstructionNode(FADDP, ST1, ST0));
        assertEquals(List.of(1, 0), states.before().get(2).slots());
        assertEquals(List.of(0, 1), states.after().get(2).slots());
        assertEquals(List.of(3), states.after().get(3).slots());
    }

    @Test
    void distinguishesDepthAndOrderConflictsAtJoins() {
        final var join = new AsmSymbol("join", AsmBinding.LOCAL);
        final var branch = new AsmInstructionNode(JZ, new AsmSymbolReference(join));
        final var label = new AsmLabelNode(join);
        final var ret = new AsmInstructionNode(RET);
        assertEquals(AsmX87Stack.Status.DEPTH_CONFLICT, analyze(2, branch, push, label, ret).before().get(2).status());
        assertEquals(AsmX87Stack.Status.ORDER_CONFLICT, analyze(2, branch, swap, label, ret).before().get(2).status());
        assertEquals(AsmX87Stack.Status.KNOWN, analyze(2, branch, swap, swap, label, ret).before().get(3).status());
        assertEquals(AsmX87Stack.Status.DEPTH_CONFLICT, analyze(0, label, push, branch).before().get(0).status());
    }

    @Test
    void boundsAndMmxReset() {
        assertEquals(AsmX87Stack.Status.UNDERFLOW, analyze(1, swap).after().get(0).status());
        assertEquals(AsmX87Stack.Status.OVERFLOW, analyze(8, push).after().get(0).status());
        final var state = analyze(0, new AsmInstructionNode(PXOR, MM1, MM2), new AsmInstructionNode(EMMS), push);
        assertEquals(AsmX87Stack.Status.UNKNOWN, state.after().get(0).status());
        assertEquals(List.of(2), state.after().get(2).slots());
    }
}

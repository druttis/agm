package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmMemoryTest {
    @Test
    void comparesSameAddressExpressionAndOverlappingByteRanges() {
        final var target = new AsmTarget(AsmMode.BITS64, Set.of());
        final var a = new AsmMemory(AsmOperandSize.DWORD, RAX, RCX, 4, 8);
        assertEquals(AsmMemoryAlias.SAME, AsmMemoryAlias.compare(a, a, target));
        assertEquals(AsmMemoryAlias.PARTIAL, AsmMemoryAlias.compare(a,
                new AsmMemory(AsmOperandSize.WORD, RAX, RCX, 4, 11), target));
        assertEquals(AsmMemoryAlias.DISJOINT, AsmMemoryAlias.compare(a,
                new AsmMemory(AsmOperandSize.WORD, RAX, RCX, 4, 12), target));
        assertEquals(AsmMemoryAlias.MAY_ALIAS, AsmMemoryAlias.compare(a,
                new AsmMemory(AsmOperandSize.DWORD, RBX, RCX, 4, 8), target));
        assertEquals(AsmMemoryAlias.SAME, AsmMemoryAlias.compare(new AsmMemory(AsmOperandSize.BYTE, EAX, -1),
                new AsmMemory(AsmOperandSize.BYTE, EAX, 0xffff_ffffL), target));
    }

    @Test
    void tracksFrameSlotsAndRestoresStack() {
        final var graph = AsmControlFlow.build(program(new AsmInstructionNode(PUSH, RBP),
                new AsmInstructionNode(MOV, RBP, RSP), new AsmInstructionNode(SUB, RSP, new AsmImmediate(32)),
                new AsmInstructionNode(MOV, new AsmMemory(AsmOperandSize.QWORD, RSP, 24), RDX),
                new AsmInstructionNode(MOV, RAX, new AsmMemory(AsmOperandSize.QWORD, RBP, -8)),
                new AsmInstructionNode(MOV, RSP, RBP), new AsmInstructionNode(POP, RBP),
                new AsmInstructionNode(RET, new AsmImmediate(8))));
        final var stack = AsmStackAnalysis.analyze(graph);
        assertEquals(-16, stack.slots().get(3).offset().bytes());
        assertEquals(AsmMemoryAlias.SAME, stack.slots().get(3).compare(stack.slots().get(4)));
        assertEquals(AsmMemoryAlias.DISJOINT, stack.implicitSlots().get(0).compare(stack.slots().get(4)));
        assertEquals(0, stack.after().get(6).stack().orElseThrow().bytes());
        assertEquals(16, stack.after().get(7).stack().orElseThrow().bytes());
        assertTrue(stack.after().get(6).frame().isEmpty());
    }

    @Test
    void pushAndPopHaveTwoSeparateStackAccesses() {
        final var mem = new AsmMemory(AsmOperandSize.QWORD, RSP, 0);
        final var graph = AsmControlFlow.build(program(new AsmInstructionNode(PUSH, mem),
                new AsmInstructionNode(POP, mem)));
        final var stack = AsmStackAnalysis.analyze(graph);
        assertEquals(0, stack.slots().get(0).offset().bytes());
        assertEquals(-8, stack.implicitSlots().get(0).offset().bytes());
        assertEquals(stack.implicitSlots().get(0), stack.implicitSlots().get(1));
        assertEquals(stack.slots().get(0), stack.slots().get(1));
    }

    @Test
    void unbalancedBranchesAndOpaqueCallsInvalidateOffsets() {
        final var join = new AsmSymbol("join", AsmBinding.LOCAL);
        final var graph = AsmControlFlow.build(program(new AsmInstructionNode(JE, new AsmSymbolReference(join)),
                new AsmInstructionNode(PUSH, AX), new AsmLabelNode(join),
                new AsmInstructionNode(MOV, RAX, new AsmMemory(AsmOperandSize.QWORD, RSP, 0))));
        final var stack = AsmStackAnalysis.analyze(graph);
        assertEquals(-2, stack.after().get(1).stack().orElseThrow().bytes());
        assertTrue(stack.before().get(2).stack().isEmpty());
        assertFalse(stack.slots().containsKey(2));
        final var calls = AsmStackAnalysis.analyze(AsmControlFlow.build(program(
                new AsmInstructionNode(CALL, new AsmSymbolReference(join)),
                new AsmInstructionNode(RET), new AsmLabelNode(join), new AsmInstructionNode(RET))));
        assertTrue(calls.after().get(0).stack().isEmpty());
        assertEquals(0, calls.before().get(2).stack().orElseThrow().bytes());
    }
}

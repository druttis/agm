package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.Programs;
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

class AsmRegisterAllocatorTest {
    private final AsmVirtualRegister a = new AsmVirtualRegister(0, AsmOperandSize.DWORD);
    private final AsmVirtualRegister b = new AsmVirtualRegister(1, AsmOperandSize.DWORD);
    private final AsmInstructionNode ret = new AsmInstructionNode(RET);

    private AsmInstructionNode init(final AsmVirtualRegister v) {
        return new AsmInstructionNode(MOV, v, new AsmImmediate(5));
    }

    private AsmOperand destination(final AsmProgramNode result, final int i) {
        return ((AsmInstructionNode) result.sections().getFirst().children().get(i)).operands().getFirst();
    }

    @Test
    void excludesAliasesAndImplicitRegisters() {
        final var abi = new AsmCallingConvention(AsmMode.BITS64, List.of(RAX, RCX, RDX, R11), List.of());
        final var program = Programs.program(init(a), new AsmInstructionNode(MOV, CH, new AsmImmediate(1)),
                new AsmInstructionNode(MUL, a), ret);
        final var result = AsmRegisterAllocator.allocate(program, abi);
        assertEquals(R11D, destination(result, 0));
        assertEquals(R11D, destination(result, 2));
        assertSame(result, AsmRegisterAllocator.allocate(result, abi));
        assertEquals(a, destination(program, 0));
    }

    @Test
    void avoidsRexAndReusesDeadTemporaries() {
        final var small = new AsmVirtualRegister(2, AsmOperandSize.BYTE);
        final var program = Programs.program(init(small), new AsmInstructionNode(MOV, AH, small), ret);
        final var result = AsmRegisterAllocator.allocate(program, AsmCallingConvention.WIN64);
        assertEquals(CL, destination(result, 0));
        final var reuse = Programs.program(init(a), new AsmInstructionNode(INC, a), init(b),
                new AsmInstructionNode(MOV, EAX, b), ret);
        final var single = new AsmCallingConvention(AsmMode.BITS64, List.of(R10), List.of());
        final var allocated = AsmRegisterAllocator.allocate(reuse, single);
        assertEquals(destination(allocated, 0), destination(allocated, 2));
    }

    @Test
    void keepsLoopCarriedValuesDistinct() {
        final var top = new AsmSymbol("top", AsmBinding.LOCAL);
        final var program = Programs.program(init(a), new AsmLabelNode(top),
                new AsmInstructionNode(DEC, a), init(b),
                new AsmInstructionNode(JNZ, new AsmSymbolReference(top)), ret);
        final var result = AsmRegisterAllocator.allocate(program, AsmCallingConvention.WIN64);
        assertNotEquals(destination(result, 0), destination(result, 3));
        final var single = new AsmCallingConvention(AsmMode.BITS64, List.of(R10), List.of());
        assertThrows(IllegalStateException.class, () -> AsmRegisterAllocator.allocate(program, single));
    }

    @Test
    void liveAcrossCallRequiresPreservedRegister() {
        final var callee = new AsmSymbol("f", AsmBinding.LOCAL);
        final var program = Programs.program(init(a), new AsmInstructionNode(CALL, new AsmSymbolReference(callee)),
                new AsmInstructionNode(MOV, EAX, a), ret, new AsmLabelNode(callee), ret);
        assertThrows(IllegalStateException.class,
                () -> AsmRegisterAllocator.allocate(program, AsmCallingConvention.WIN64));
        final var abi = new AsmCallingConvention(AsmMode.BITS64, List.of(R10), List.of(R12));
        assertEquals(R12D, destination(AsmRegisterAllocator.allocate(program, abi), 0));
        assertThrows(IllegalArgumentException.class, () -> AsmRegisterAllocator.allocate(program,
                AsmCallingConvention.WIN32_CDECL));
    }
}

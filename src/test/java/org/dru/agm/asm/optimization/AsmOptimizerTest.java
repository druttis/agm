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

class AsmOptimizerTest {
    private final AsmInstructionNode ret = new AsmInstructionNode(RET);
    private final AsmInstructionNode zero = new AsmInstructionNode(MOV, EAX, new AsmImmediate(0));
    private final AsmSymbol next = new AsmSymbol("next", AsmBinding.GLOBAL);
    private final AsmInstructionNode jump = new AsmInstructionNode(JMP, new AsmSymbolReference(next));
    private final AsmLabelNode label = new AsmLabelNode(next);

    @Test
    void rewritesReachFixedPointAcrossNestedBlocks() {
        final var compare = new AsmInstructionNode(CMP, EAX, ECX);
        final var original = Programs.program(new AsmBlockNode(List.of(zero, compare, jump,
                new AsmInstructionNode(DIV, ECX))), label, ret);
        final var result = AsmOptimizer.optimize(original);
        assertSame(result, AsmOptimizer.optimize(result));
        final var children = result.sections().getFirst().children();
        assertSame(label, children.get(1));
        assertSame(ret, children.getLast());
        final var block = (AsmBlockNode) children.getFirst();
        assertEquals(2, block.children().size());
        final var xor = (AsmInstructionNode) block.children().getFirst();
        assertEquals(XOR, xor.opcode());
        assertEquals(List.of(EAX, EAX), xor.operands());
        assertSame(compare, block.children().getLast());
        for (final int value : new int[]{0, 1, -1, Integer.MIN_VALUE, Integer.MAX_VALUE})
            assertEquals(((AsmImmediate) zero.operands().getLast()).value(), value ^ value);
    }

    @Test
    void preservesLiveFlagsUpperBitsAndPossibleFaults() {
        for (final var program : List.of(Programs.program(zero, ret),
                Programs.program(zero, new AsmInstructionNode(ADC, EAX, ECX), ret),
                Programs.program(zero, new AsmInstructionNode(CMP, EAX,
                        new AsmMemory(AsmOperandSize.DWORD, RAX, 0)), ret),
                Programs.program(new AsmInstructionNode(MOV, EAX, EAX), ret))) {
            assertSame(program, AsmOptimizer.optimize(program));
        }
        final var program = Programs.program(new AsmInstructionNode(MOV, RAX, RAX), ret);
        assertEquals(List.of(ret), AsmOptimizer.optimize(program).sections().getFirst().children());
    }

    @Test
    void keepsEntryPointsPaddingAndIndirectOrRelativeTargets() {
        for (final var program : List.of(Programs.program(ret, label, zero, ret),
                Programs.program(jump, new AsmAlignNode(16), label, ret),
                Programs.program(new AsmInstructionNode(JMP, RAX), zero, ret),
                Programs.program(new AsmInstructionNode(JMP, new AsmSymbolReference(next, 2)), zero, label, ret),
                Programs.program(ret, new AsmDataNode(AsmOperandSize.BYTE, new byte[1]), zero))) {
            assertSame(program, AsmOptimizer.optimize(program));
        }
    }
}

package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.Programs;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmInstructionOptimizerTest {
    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static AsmImmediate k(final long n) {
        return new AsmImmediate(n);
    }

    private final AsmInstructionNode cmp = op(CMP, RAX, RCX);
    private final AsmInstructionNode ret = op(RET);

    private List<AsmNode> optimize(final boolean stack, final AsmNode... nodes) {
        final var result = AsmOptimizer.optimize(Programs.program(nodes), stack);
        assertSame(result, AsmOptimizer.optimize(result, stack));
        return result.sections().getFirst().children();
    }

    private void unchanged(final AsmNode... nodes) {
        final var program = Programs.program(nodes);
        assertSame(program, AsmOptimizer.optimize(program));
    }

    @Test
    void wrapsConstantsAndPreservesFlags() {
        final var move = op(MOV, AL, k(255));
        final var add = op(ADD, AL, k(4));
        final var folded = (AsmInstructionNode) optimize(false, move, add, cmp, ret).getFirst();
        assertEquals(MOV, folded.opcode());
        assertEquals(List.of(AL, k(3)), folded.operands());
        unchanged(move, add, ret);
        unchanged(move, add, op(ADC, EBX, EAX), ret);
        final var label = new AsmLabelNode(new AsmSymbol("other", AsmBinding.GLOBAL));
        unchanged(move, label, add, cmp, ret);
    }

    @Test
    void identitiesAndWidth() {
        assertEquals(List.of(cmp, ret), optimize(false, op(AND, RAX, k(-1)), op(ADD, BX, k(0)), cmp, ret));
        final var result = (AsmInstructionNode) optimize(false, op(SUB, EAX, k(0)), cmp, ret).getFirst();
        assertEquals(MOV, result.opcode());
        assertEquals(List.of(EAX, EAX), result.operands());
        unchanged(op(ADD, RAX, k(0)), ret);
        unchanged(op(ADD, RAX, k(0)), op(DIV, RBX), cmp, ret);
    }

    @Test
    void reducesPowerOfTwoOnlyWhenFlagsAreDead() {
        final var mul = op(IMUL, EAX, EAX, k(8));
        final var shift = (AsmInstructionNode) optimize(false, mul, cmp, ret).getFirst();
        assertEquals(SHL, shift.opcode());
        assertEquals(List.of(EAX, k(3)), shift.operands());
        for (final int value : new int[]{0, -1, 5, Integer.MAX_VALUE, Integer.MIN_VALUE})
            assertEquals(value * 8, value << 3);
        unchanged(mul, ret);
        unchanged(op(IMUL, EAX, ECX, k(8)), cmp, ret);
        unchanged(op(IMUL, EAX, EAX, k(3)), cmp, ret);
    }

    @Test
    void combinesMoveAndOffsetAndSimplifiesLea() {
        final var move = op(MOV, RAX, RDX);
        final var sub = op(SUB, RAX, k(7));
        final var result = optimize(false, move, sub, cmp, ret);
        assertEquals(3, result.size());
        final var lea = (AsmInstructionNode) result.getFirst();
        assertEquals(LEA, lea.opcode());
        assertEquals(List.of(RAX, new AsmMemory(AsmOperandSize.QWORD, RDX, -7)), lea.operands());
        unchanged(move, sub, ret);
        unchanged(move, op(SUB, RAX, k(Integer.MIN_VALUE)), cmp, ret);
        final var simple = op(LEA, RAX, new AsmMemory(AsmOperandSize.QWORD, RDX, 0));
        assertEquals(MOV, ((AsmInstructionNode) optimize(false, simple, ret).getFirst()).opcode());
        unchanged(lea, ret);
    }

    @Test
    void deletesRepeatedCopiesAndDeadWrites() {
        final var first = op(MOV, EAX, ECX);
        final var last = op(MOV, EAX, k(17));
        assertEquals(List.of(first, ret), optimize(false, first, first, ret));
        assertEquals(List.of(last, ret), optimize(false, first, last, ret));
        unchanged(first, op(MOV, EAX, EAX), ret);
        unchanged(first, op(MOV, AX, CX), ret);
        unchanged(op(MOV, EAX, new AsmMemory(AsmOperandSize.DWORD, RSP, 0)), last, ret);
    }

    @Test
    void restrictsMemoryEliminationToOptedInPrivateSlots() {
        final var slot = new AsmMemory(AsmOperandSize.QWORD, RSP, 8);
        for (final var access : List.of(op(MOV, slot, RAX), op(MOV, RAX, slot))) {
            unchanged(access, access, ret);
            assertEquals(List.of(access, ret), optimize(true, access, access, ret));
        }
        final var load = op(MOV, RSP, slot);
        assertEquals(List.of(load, load, ret), optimize(true, load, load, ret));
        final var other = op(MOV, RAX, new AsmMemory(AsmOperandSize.QWORD, RBX, 0));
        assertEquals(List.of(other, other, ret), optimize(true, other, other, ret));
    }
}

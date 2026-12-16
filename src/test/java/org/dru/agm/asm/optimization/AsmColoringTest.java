package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmColoringTest {
    private final AsmVirtualRegister a = temp(0);
    private final AsmVirtualRegister b = temp(1);
    private final AsmInstructionNode ret = op(RET);
    private final AsmCallingConvention one = new AsmCallingConvention(AsmMode.BITS64, List.of(R10), List.of());

    private static AsmVirtualRegister temp(final int id) {
        return new AsmVirtualRegister(id, AsmOperandSize.DWORD);
    }

    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static List<AsmInstructionNode> lower(final AsmCallingConvention abi, final AsmNode... input) {
        final var result = AsmRegisterAllocator.allocate(Programs.program(input), abi);
        return AsmControlFlow.build(result).sites().stream().map(AsmControlFlow.Site::node).toList();
    }

    @Test
    void coalescesOnlyWhenTheSourceDies() {
        final var result = lower(one, op(MOV, a, ECX), op(MOV, b, a), op(MOV, EAX, b), ret);
        assertEquals(3, result.size());
        assertEquals(R10D, result.getFirst().operands().getFirst());
        final var separate = lower(AsmCallingConvention.WIN64, op(MOV, a, ECX), op(MOV, b, a),
                op(INC, b), op(ADD, a, b), op(MOV, EAX, a), ret);
        assertEquals(6, separate.size());
        assertNotEquals(separate.get(1).operands().getFirst(), separate.get(1).operands().getLast());
    }

    @Test
    void rematerializesWithoutAFrame() {
        final var result = lower(one, op(MOV, a, new AsmImmediate(5)), op(MOV, b, new AsmImmediate(8)),
                op(MOV, EAX, a), op(ADD, EAX, b), ret);
        assertTrue(result.stream().noneMatch(n -> n.opcode() == LEA));
        assertEquals(List.of(R10D, new AsmImmediate(5)), result.getFirst().operands());
        assertEquals(List.of(R10D, new AsmImmediate(8)), result.get(2).operands());
    }

    @Test
    void splitsRangesReusesSlotsAndBalancesFrame() {
        final var result = lower(one, op(MOV, a, ECX), op(MOV, b, EDX), op(ADD, a, b),
                op(MOV, EAX, a), op(MOV, temp(2), ECX), op(MOV, temp(3), EDX),
                op(ADD, EAX, temp(2)), op(ADD, EAX, temp(3)), ret);
        final var slots = new HashSet<Long>();
        for (final var n : result)
            if (n.opcode() != LEA)
                for (final var arg : n.operands())
                    if (arg instanceof AsmMemory m)
                        slots.add(m.displacement());
        assertEquals(Set.of(0L, 8L), slots);
        assertEquals(LEA, result.getFirst().opcode());
        assertEquals(LEA, result.get(result.size() - 2).opcode());
        final var graph = AsmControlFlow.build(Programs.program(result.toArray(AsmNode[]::new)));
        final var stack = AsmStackAnalysis.analyze(graph);
        assertEquals(-24, stack.after().get(0).stack().orElseThrow().bytes());
        assertEquals(0, stack.before().get(result.size() - 1).stack().orElseThrow().bytes());
    }

    @Test
    void simdFamiliesAvoidFixedRegistersAndRespectMmxBoundaries() {
        final var x = AsmVirtualRegister.xmm(0);
        final var m = AsmVirtualRegister.mmx(0);
        final var result = lower(AsmCallingConvention.WIN64, op(MOVAPS, x, XMM0), op(ADDPS, x, XMM1),
                op(MOVAPS, XMM0, x), op(MOVQ, m, MM0), op(PADDD, m, MM1), op(MOVQ, MM0, m), op(EMMS), ret);
        assertEquals(XMM2, result.getFirst().operands().getFirst());
        assertEquals(MM2, result.get(3).operands().getFirst());
        assertThrows(IllegalStateException.class, () -> lower(one, op(MOVQ, m, MM0), op(EMMS),
                op(MOVQ, MM1, m), ret));
    }

    @Test
    void rejectsUnrelocatableStackAccess() {
        assertThrows(IllegalStateException.class, () -> lower(one, op(MOV, a, ECX), op(MOV, b, EDX),
                op(ADD, a, b), op(MOV, EAX, new AsmMemory(AsmOperandSize.DWORD, RSP, 0)), ret));
    }
}

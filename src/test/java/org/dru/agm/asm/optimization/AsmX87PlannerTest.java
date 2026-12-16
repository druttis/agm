package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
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

class AsmX87PlannerTest {
    private final AsmVirtualRegister a = AsmVirtualRegister.x87(0);
    private final AsmVirtualRegister b = AsmVirtualRegister.x87(1);
    private final AsmVirtualRegister c = AsmVirtualRegister.x87(2);
    private final AsmMemory out = new AsmMemory(AsmOperandSize.DWORD, RAX, 0);

    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private List<AsmOpcode> plan(final AsmNode... input) {
        final var result = AsmRegisterAllocator.allocate(program(input), AsmCallingConvention.WIN64);
        final var graph = AsmControlFlow.build(result);
        final var analysis = AsmX87Stack.analyze(graph, 0);
        for (final var state : analysis.after().values())
            assertEquals(AsmX87Stack.Status.KNOWN, state.status());
        assertTrue(analysis.after().get(graph.sites().size() - 1).slots().isEmpty());
        return graph.sites().stream().map(s -> s.node().opcode()).toList();
    }

    @Test
    void picksPoppingFormsInBothOrders() {
        assertEquals(List.of(FLD1, FLDPI, FSUBP, FSTP, RET), plan(op(FLD1, a), op(FLDPI, b),
                op(FSUB, c, a, b), op(FST, out, c), op(RET)));
        assertEquals(List.of(FLDPI, FLD1, FDIVRP, FSTP, RET), plan(op(FLDPI, b), op(FLD1, a),
                op(FDIV, c, a, b), op(FSTP, out, c), op(RET)));
    }

    @Test
    void retainsExtendedSourceAndExplicitReload() {
        final var code = plan(op(FLD1, a), op(FST, out, a), op(FLD, b, out),
                op(FSUB, c, a, b), op(FST, out, c), op(RET));
        assertEquals(List.of(FLD1, FST, FLD, FSUBP, FSTP, RET), code);
        assertEquals(List.of(FLD1, FLD, FSQRT, FDIVP, FSTP, RET),
                plan(op(FLD1, a), op(FSQRT, b, a), op(FDIV, c, a, b), op(FST, out, c), op(RET)));
    }

    @Test
    void keepsLiveInputAndUsesReverseOperation() {
        final var code = plan(op(FLD1, a), op(FLDPI, b), op(FSUB, c, a, b),
                op(FADD, b, a, c), op(FST, out, b), op(RET));
        assertTrue(code.contains(FSUBR));
        assertFalse(code.contains(FLD));
    }

    @Test
    void balancesDifferentSuccessorsAndLoopBackEdges() {
        final var label = new AsmSymbol("join", AsmBinding.LOCAL);
        final var code = plan(op(FLD1, a), op(FLDPI, b), op(JZ, new AsmSymbolReference(label)),
                op(FST, out, b), new AsmLabelNode(label), op(FST, out, a), op(RET));
        assertTrue(code.contains(JMP));
        plan(op(FLD1, a), op(FLDPI, b), new AsmLabelNode(label), op(FST, out, a),
                op(JNZ, new AsmSymbolReference(label)), op(FST, out, b), op(RET));
    }

    @Test
    void rejectsUndefinedInputsAndStackOverflow() {
        assertThrows(IllegalArgumentException.class, () -> plan(op(FLD1, a),
                op(MOVQ, AsmVirtualRegister.mmx(0), MM1), op(FST, out, a), op(RET)));
        assertThrows(IllegalArgumentException.class, () -> plan(op(FST, out, a), op(RET)));
        final var nodes = new ArrayList<AsmNode>();
        for (int i = 0; i < 9; i++)
            nodes.add(op(FLD1, AsmVirtualRegister.x87(i)));
        for (int i = 0; i < 9; i++)
            nodes.add(op(FST, out, AsmVirtualRegister.x87(i)));
        assertThrows(IllegalStateException.class, () -> plan(nodes.toArray(AsmNode[]::new)));
    }

    @Test
    void physicalRulesRespectUnknownDepthAndRounding() {
        final var swap = op(FXCH, ST1);
        final var raw = program(swap, swap, op(FLD, ST0), op(FSTP, ST0), op(FST, out), op(FSTP, ST0), op(RET));
        assertSame(raw, AsmOptimizer.optimizeX87(raw, 0));
        final var result = AsmOptimizer.optimizeX87(raw, 2);
        assertSame(result, AsmOptimizer.optimizeX87(result, 2));
        final var graph = AsmControlFlow.build(result);
        assertEquals(2, graph.sites().size());
        assertEquals(FSTP, graph.sites().getFirst().node().opcode());
        final var rounded = program(op(FSTP, out), op(FLD, out), op(RET));
        assertSame(rounded, AsmOptimizer.optimizeX87(rounded, 1));
    }
}

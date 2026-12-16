package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.Programs;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmBranchTest {
    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private final AsmLabelNode a = new AsmLabelNode(new AsmSymbol("a", AsmBinding.LOCAL));
    private final AsmLabelNode b = new AsmLabelNode(new AsmSymbol("b", AsmBinding.GLOBAL));
    private final AsmSymbolReference x = new AsmSymbolReference(a.symbol());
    private final AsmSymbolReference y = new AsmSymbolReference(b.symbol());
    private final AsmInstructionNode ret = op(RET);
    private final AsmInstructionNode inc = op(INC, EAX);
    private final AsmInstructionNode dec = op(DEC, EAX);

    private List<AsmNode> run(final AsmNode... nodes) {
        final var result = AsmOptimizer.optimize(Programs.program(nodes));
        AsmValidationVisitor.validate(result);
        assertSame(result, AsmOptimizer.optimize(result));
        return result.sections().getFirst().children();
    }

    @Test
    void threadsChainsButTerminatesOnCycles() {
        final var result = run(op(JZ, x), inc, ret, a, op(JMP, y), b, ret);
        assertEquals(List.of(y), ((AsmInstructionNode) result.getFirst()).operands());
        final var cycle = run(a, op(JMP, y), b, op(JMP, x));
        assertTrue(cycle.contains(a));
        assertTrue(cycle.contains(b));
    }

    @Test
    void foldsKnownConditionsAndInvertsUnknownOnes() {
        final var cmp = op(CMP, EAX, EAX);
        assertEquals(List.of(cmp, inc, a, ret), run(cmp, op(JNE, x), inc, a, ret));
        assertFalse(run(cmp, op(JE, x), inc, a, ret).contains(inc));
        final var inverted = run(op(JZ, x), op(JMP, y), a, inc, ret, b, dec, ret);
        final var branch = (AsmInstructionNode) inverted.getFirst();
        assertEquals(JNE, branch.opcode());
        assertEquals(List.of(y), branch.operands());
        final var indirect = op(JMP, RAX);
        assertEquals(5,
                run(cmp, op(JE, x), inc, a, indirect).size());
    }

    @Test
    void mergesOnlyPrivateSingleUseBoundaries() {
        assertEquals(List.of(inc, ret), run(inc, op(JMP, x), a, ret));
        assertEquals(List.of(inc, b, ret), run(inc, op(JMP, y), b, ret));
        final var addr = op(MOV, RAX, x);
        assertEquals(List.of(addr, a, ret), run(addr, op(JMP, x), a, ret));
    }

    @Test
    void sharesIdenticalBlocksAndCommonReturnTails() {
        assertEquals(List.of(b, inc, ret), run(op(JE, y), inc, ret, b, inc, ret));
        final var branch = op(JE, y);
        assertEquals(List.of(branch, dec, b, inc, ret), run(branch, dec, inc, ret, b, inc, ret));
        assertEquals(List.of(branch, inc, ret, b, dec, ret), run(branch, inc, ret, b, dec, ret));
    }

    @Test
    void selectsRegistersOnlyAndChecksTarget() {
        final var branch = op(JZ, x);
        final var move = op(MOV, RAX, RBX);
        final var cmov = (AsmInstructionNode) run(branch, move, a, ret).getFirst();
        assertEquals(CMOVNE, cmov.opcode());
        final var source = Programs.program(branch, move, a, ret);
        final var target = new AsmTarget(AsmMode.BITS64, Set.of());
        final var restricted = new AsmProgramNode(target, source.symbols(), source.sections());
        assertSame(restricted, AsmOptimizer.optimize(restricted));
        final var effects = AsmEffects.analyze(cmov, source.target());
        assertEquals(Set.of(RAX, RBX), effects.reads());
        assertEquals(Set.of(AsmEffects.Flag.ZF), effects.flagsRead());
        assertEquals(AsmEffects.Flow.NEXT, effects.flow());
        assertSame(branch, run(branch, op(MOV, EAX, EBX), a, ret).getFirst());
        assertSame(branch, run(branch, op(MOV, RAX, new AsmMemory(AsmOperandSize.QWORD, RBX, 0)), a, ret).getFirst());
        final var set = run(op(MOV, AL, new AsmImmediate(0)), op(JNE, x),
                op(MOV, AL, new AsmImmediate(1)), a, ret);
        assertEquals(SETE, ((AsmInstructionNode) set.getFirst()).opcode());
    }

    @Test
    void movesClosedBlocksOnly() {
        assertEquals(List.of(b, dec, ret, a, inc, ret), run(op(JMP, y), a, inc, ret, b, dec, ret));
        final var jump = op(JMP, y);
        assertEquals(List.of(jump, a, inc, b, ret), run(jump, a, inc, b, ret));
    }
}

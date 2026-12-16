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

class AsmDominatorsTest {
    private final AsmSymbol header = new AsmSymbol("header", AsmBinding.LOCAL);
    private final AsmSymbol end = new AsmSymbol("end", AsmBinding.LOCAL);
    private final AsmInstructionNode ret = new AsmInstructionNode(RET);
    private final AsmInstructionNode nop = new AsmInstructionNode(NOP);

    private static AsmDominators analyze(final AsmNode... nodes) {
        return AsmDominators.analyze(AsmControlFlow.build(program(nodes)));
    }

    @Test
    void joinsAndUnreachableCode() {
        final var d = analyze(new AsmInstructionNode(JE, new AsmSymbolReference(end)), nop,
                new AsmLabelNode(end), ret, nop);
        assertEquals(0, d.immediate().get(2));
        assertTrue(d.dominates(0, 2));
        assertFalse(d.dominates(1, 2));
        assertFalse(d.dominates(3, 3));
        assertTrue(d.loops().isEmpty());
        assertTrue(analyze().immediate().isEmpty());
    }

    @Test
    void combinesMultipleLatchesAndFindsLoopExits() {
        final var back = new AsmInstructionNode(JNZ, new AsmSymbolReference(header));
        final var d = analyze(nop, new AsmLabelNode(header), nop, back, nop, back, ret);
        assertEquals(1, d.loops().size());
        final var loop = d.loops().getFirst();
        assertEquals(1, loop.header());
        assertEquals(Set.of(2, 4), loop.latches());
        assertEquals(Set.of(1, 2, 3, 4), loop.body());
        assertEquals(Set.of(5), loop.exits());
        assertTrue(d.dominates(1, 4));
    }

    @Test
    void selfLoopAndIndependentEntries() {
        final var entry = new AsmSymbol("entry", AsmBinding.GLOBAL);
        final var d = analyze(new AsmLabelNode(header), new AsmInstructionNode(JE, new AsmSymbolReference(header)),
                new AsmLabelNode(entry), ret);
        assertEquals(Set.of(0), d.loops().getFirst().body());
        assertEquals(AsmDominators.ROOT, d.immediate().get(1));
        assertFalse(d.dominates(0, 1));
    }
}

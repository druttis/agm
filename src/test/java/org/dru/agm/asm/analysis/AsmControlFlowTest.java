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

class AsmControlFlowTest {
    @Test
    void splitsLoopsAndTracksCallsSeparately() {
        final var top = new AsmSymbol("top", AsmBinding.LOCAL);
        final var target = new AsmSymbolReference(top);
        final var cfg = AsmControlFlow.build(Programs.program(new AsmInstructionNode(CALL, target),
                new AsmInstructionNode(RET), new AsmLabelNode(top),
                new AsmInstructionNode(DEC, EAX), new AsmInstructionNode(JNZ, target), new AsmInstructionNode(RET)));
        assertEquals(4, cfg.blocks().size());
        assertEquals(2, cfg.sites().getFirst().target());
        assertEquals(List.of(1), cfg.blocks().getFirst().successors());
        assertEquals(List.of(4, 2), cfg.blocks().get(2).successors());
        assertTrue(cfg.blocks().getLast().successors().isEmpty());
    }

    @Test
    void dataAndIndirectJumpsEndKnownFlow() {
        final var graph = AsmControlFlow.build(Programs.program(new AsmInstructionNode(NOP),
                new AsmDataNode(AsmOperandSize.BYTE, new byte[1]), new AsmInstructionNode(JMP, RAX)));
        assertEquals(2, graph.blocks().size());
        assertTrue(graph.layoutSensitive());
        assertTrue(graph.sites().stream().allMatch(s -> s.unknownExit() && s.successors().isEmpty()));
        assertTrue(AsmControlFlow.build(Programs.program()).blocks().isEmpty());
    }
}

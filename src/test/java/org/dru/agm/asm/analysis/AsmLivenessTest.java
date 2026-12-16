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

class AsmLivenessTest {
    @Test
    void loopBackEdgeCarriesRegistersAndFlags() {
        final var top = new AsmSymbol("top", AsmBinding.LOCAL);
        final var graph = AsmControlFlow.build(Programs.program(new AsmLabelNode(top),
                new AsmInstructionNode(ADC, EAX, ECX), new AsmInstructionNode(DEC, EDX),
                new AsmInstructionNode(JNZ, new AsmSymbolReference(top)), new AsmInstructionNode(RET)));
        final var live = AsmLiveness.analyze(graph, new AsmLiveness.Live(Set.of(EAX), Set.of()));
        assertTrue(live.after().get(2).overlaps(CH));
        assertTrue(live.after().get(1).flags().containsAll(Set.of(AsmEffects.Flag.CF, AsmEffects.Flag.ZF)));
        assertFalse(live.before().get(1).flags().contains(AsmEffects.Flag.ZF));
        assertFalse(live.after().get(2).overlaps(BX));
    }

    @Test
    void fullWritesKillAliasesAndCallsAreBarriers() {
        final var graph = AsmControlFlow.build(Programs.program(new AsmInstructionNode(MOV, EAX, EBX),
                new AsmInstructionNode(MOV, AL, BL), new AsmInstructionNode(CALL, RCX),
                new AsmInstructionNode(RET)));
        final var live = AsmLiveness.analyze(graph);
        assertFalse(live.before().getFirst().overlaps(RAX));
        assertTrue(live.before().get(1).overlaps(AH));
        assertTrue(live.before().get(2).overlaps(R15));
        assertFalse(live.before().get(2).flags().isEmpty());
    }
}

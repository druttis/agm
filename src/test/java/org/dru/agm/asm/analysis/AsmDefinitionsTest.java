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

class AsmDefinitionsTest {
    private final AsmSymbol top = new AsmSymbol("loop", AsmBinding.LOCAL);
    private final AsmInstructionNode set = new AsmInstructionNode(MOV, EAX, new AsmImmediate(5));

    @Test
    void partialWritesAndLoopCarriedUses() {
        final var graph = AsmControlFlow.build(program(set, new AsmLabelNode(top),
                new AsmInstructionNode(INC, AH), new AsmInstructionNode(JNZ, new AsmSymbolReference(top)),
                new AsmInstructionNode(MOV, EBX, EAX)));
        final var facts = AsmReachingDefinitions.analyze(graph);
        assertEquals(Set.of(0, 1), facts.before().get(1).register(AH));
        assertEquals(Set.of(0), facts.after().get(1).register(AL));
        assertEquals(Set.of(1), facts.after().get(1).register(AH));
        assertEquals(Set.of(0, 1), facts.after().get(1).register(RAX));
        assertEquals(Set.of(-1), facts.before().get(1).flag(AsmEffects.Flag.CF));
        final var chains = AsmDefUse.analyze(graph);
        assertEquals(Set.of(0, 1), chains.definitionsOf().get(3));
        assertEquals(Set.of(1, 2, 3), chains.usesOf().get(1));
    }

    @Test
    void distinguishesOccurrencesAndUnknownCallEffects() {
        final var graph = AsmControlFlow.build(program(set, set, new AsmInstructionNode(CALL, new AsmSymbolReference(top)),
                new AsmInstructionNode(RET), new AsmLabelNode(top), new AsmInstructionNode(RET)));
        final var facts = AsmReachingDefinitions.analyze(graph);
        assertEquals(Set.of(1, 2), facts.before().get(3).register(EAX));
        assertTrue(AsmDefUse.analyze(graph).usesOf().get(1).contains(2));
        assertEquals(Set.of(-1), facts.before().get(4).register(EAX));
    }

    @Test
    void memoryAndAddressDependencies() {
        final var mem = new AsmMemory(AsmOperandSize.DWORD, RAX, 8);
        final var graph = AsmControlFlow.build(program(set, new AsmInstructionNode(MOV, mem, EBX),
                new AsmInstructionNode(MOV, ECX, mem)));
        assertEquals(Set.of(-1, 0, 1), AsmDefUse.analyze(graph).definitionsOf().get(2));
    }
}

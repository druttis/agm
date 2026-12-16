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

class AsmValuesTest {
    private static AsmValues values(final AsmNode... nodes) {
        return AsmValues.analyze(AsmControlFlow.build(program(nodes)));
    }

    private static AsmInstructionNode set(final AsmRegister r, final long value) {
        return new AsmInstructionNode(MOV, r, new AsmImmediate(value));
    }

    @Test
    void partialWritesWrapAndZeroExtend() {
        final var facts = values(set(RAX, -1), set(AH, 0), new AsmInstructionNode(INC, AL),
                new AsmInstructionNode(MOVZX, EAX, AL), set(AL, -1), new AsmInstructionNode(MOVSX, EDX, AL));
        assertEquals(-65536, facts.after().get(2).constant(RAX).orElseThrow());
        assertEquals(0, facts.after().get(3).constant(RAX).orElseThrow());
        assertEquals(0xffff_ffffL, facts.after().get(5).constant(RDX).orElseThrow());
    }

    @Test
    void joinsKeepOnlyCommonBits() {
        final var join = new AsmSymbol("join", AsmBinding.LOCAL);
        final var facts = values(set(EAX, 8), new AsmInstructionNode(JE, new AsmSymbolReference(join)),
                set(EAX, 10), new AsmLabelNode(join), new AsmInstructionNode(MOV, EBX, EAX));
        final var bits = facts.after().get(3).bits(EBX);
        assertTrue(bits.constant().isEmpty());
        assertEquals(8, bits.signedMin());
        assertEquals(10, bits.signedMax());
        assertEquals(8, bits.ones());
        assertEquals(0xffff_fff5L, bits.zeros());
    }

    @Test
    void copiesPropagateTransitivelyAndExpireOnAliasWrites() {
        final var facts = values(new AsmInstructionNode(MOV, EBX, EAX),
                new AsmInstructionNode(MOV, ECX, EBX), set(AH, 1),
                new AsmInstructionNode(CALL, new AsmSymbolReference(new AsmSymbol("f", AsmBinding.LOCAL))),
                new AsmLabelNode(new AsmSymbol("f", AsmBinding.LOCAL)), new AsmInstructionNode(RET));
        assertTrue(facts.after().get(1).copies().contains(new AsmValues.Copy(ECX, EAX)));
        assertEquals(Set.of(new AsmValues.Copy(ECX, EBX)), facts.after().get(2).copies());
        assertTrue(facts.after().get(3).copies().isEmpty());
        assertTrue(facts.after().get(3).constant(AH).isEmpty());
    }

    @Test
    void loopConvergesAndMaskBoundsUnknownInput() {
        final var loop = new AsmSymbol("head", AsmBinding.LOCAL);
        final var facts = values(set(EAX, 0), new AsmLabelNode(loop), new AsmInstructionNode(INC, EAX),
                new AsmInstructionNode(JNZ, new AsmSymbolReference(loop)),
                new AsmInstructionNode(AND, EAX, new AsmImmediate(15)));
        assertTrue(facts.before().get(1).constant(EAX).isEmpty());
        final var bits = facts.after().get(3).bits(RAX);
        assertEquals(15, bits.unsignedMax().intValueExact());
        assertEquals(0, bits.signedMin());
        final var negative = AsmKnownBits.constant(64, -1);
        assertEquals(-1, negative.signedMax());
        assertEquals("18446744073709551615", negative.unsignedMin().toString());
    }
}

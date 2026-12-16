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

class AsmSymbolAnalysisTest {
    @Test
    void distinguishesActualExtensionsAndReferenceKinds() {
        final var label = new AsmSymbol("dest", AsmBinding.LOCAL);
        final var m = new AsmMemory(AsmOperandSize.QWORD, null, RIP, null, 1, 4, label);
        final var call = new AsmInstructionNode(CALL, new AsmSymbolReference(label));
        final var result = AsmSymbolAnalysisVisitor.analyze(Programs.program(call, call,
                new AsmInstructionNode(CALL, m), new AsmInstructionNode(LEA, RAX, m),
                new AsmLabelNode(label), new AsmInstructionNode(ADDSD, XMM0, XMM1)));
        assertEquals(Set.of(AsmFeature.SSE2), result.features());
        assertTrue(result.indirectControl());
        assertEquals(List.of("CALL", "CALL", "MEMORY", "ADDRESS"),
                result.references().stream().map(r -> r.use().name()).toList());
        assertEquals(1, result.references().get(1).instruction());
        assertEquals(4, result.references().getLast().addend());
    }
}

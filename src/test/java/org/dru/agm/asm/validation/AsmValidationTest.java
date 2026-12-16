package org.dru.agm.asm.validation;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.module.AsmBinding.*;
import static org.dru.agm.asm.module.AsmSection.*;
import static org.dru.agm.asm.validation.AsmValidationVisitor.validate;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmValidationTest {
    private final AsmSymbol label = new AsmSymbol("next", LOCAL);
    private final AsmLabelNode definition = new AsmLabelNode(label);
    private final AsmInstructionNode jump = new AsmInstructionNode(JMP, new AsmSymbolReference(label));

    private static AsmProgramNode program(final List<AsmSymbol> symbols, final AsmSectionNode... sections) {
        return new AsmProgramNode(new AsmTarget(AsmMode.BITS32, Set.of()),
                new AsmSymbolTable(symbols, List.of()), List.of(sections));
    }

    private static AsmSectionNode text(final AsmNode... nodes) {
        return new AsmSectionNode(TEXT, List.of(nodes));
    }

    private static void invalid(final AsmProgramNode program, final String message) {
        final var e = assertThrows(IllegalArgumentException.class, () -> validate(program));
        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    @Test
    void forwardReferencesAndNestedDefinitions() {
        validate(program(List.of(label), text(jump, new AsmBlockNode(List.of(definition)))));
        invalid(program(List.of(label), text(jump)), "Missing definition");
        invalid(program(List.of(label), text(definition, definition)), "Duplicate definition");
        invalid(program(List.of(), text(definition)), "Undeclared symbol");
        invalid(program(List.of(), text(jump)), "Undeclared symbol");
        invalid(program(List.of(new AsmSymbol("next", EXTERN)), text(jump)), "Conflicting declaration");
        final var address = new AsmMemory(DWORD, null, null, null, 1, 0, label);
        invalid(program(List.of(), text(new AsmInstructionNode(MOV, EAX, address))), "Undeclared symbol");
    }

    @Test
    void rejectsDuplicateSectionAndInvalidContents() {
        invalid(program(List.of(), text(), text()), "Duplicate section");
        invalid(program(List.of(), new AsmSectionNode(BSS, List.of(new AsmDataNode(BYTE, new byte[1])))),
                "Initialized data");
        invalid(program(List.of(), text(new AsmReserveNode(DWORD, 1))), "Reserve");
        invalid(program(List.of(), new AsmSectionNode(BSS, List.of(new AsmReserveNode(DWORD, Long.MAX_VALUE)))),
                "overflows");
        invalid(program(List.of(), new AsmSectionNode(DATA, List.of(new AsmInstructionNode(RET)))), "executable");
        final var fn = new AsmSymbol("f", GLOBAL, AsmSymbolKind.FUNCTION);
        invalid(program(List.of(fn), new AsmSectionNode(DATA,
                List.of(new AsmFunctionNode(fn, new AsmBlockNode(List.of()))))), "executable");
        invalid(program(List.of(fn), text(new AsmFunctionNode(fn, new AsmBlockNode(List.of())),
                new AsmLabelNode(fn))), "Duplicate definition");
    }

    @Test
    void checksEveryInstructionAgainstTarget() {
        invalid(program(List.of(), text(new AsmInstructionNode(MOV, EAX, BX))), "Invalid MOV");
        invalid(program(List.of(), text(new AsmBlockNode(List.of(new AsmInstructionNode(INC, RAX))))), "Invalid INC");
        invalid(program(List.of(), text(new AsmInstructionNode(FSIN))), "Invalid FSIN");
        invalid(program(List.of(), text(new AsmInstructionNode(MOVSS, XMM0, XMM1))), "Invalid MOVSS");
    }
}

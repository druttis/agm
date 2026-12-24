package org.dru.agm.asm.instruction;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.analysis.AsmSimdAccess;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.dru.agm.asm.instruction.AsmEffects.Flag.*;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmFeature.*;
import static org.dru.agm.asm.x86.AsmMode.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmInstructionTest {
    private static final AsmTarget ALL = new AsmTarget(BITS64, Set.of(X87, MMX, SSE2));
    private static final AsmTarget LEGACY = new AsmTarget(BITS16, Set.of());
    private static final AsmTarget BASE = new AsmTarget(BITS32, Set.of());
    private static final AsmSymbolReference DEST = new AsmSymbolReference(new AsmSymbol("entry", AsmBinding.LOCAL));

    private static AsmEffects effects(final AsmOpcode op, final AsmOperand... args) {
        return AsmEffects.analyze(new AsmInstructionNode(op, args), ALL);
    }

    private static void invalid(final AsmTarget target, final AsmOpcode op, final AsmOperand... args) {
        assertThrows(IllegalArgumentException.class,
                () -> AsmInstructions.resolve(new AsmInstructionNode(op, args), target));
    }

    @Test
    void convertSignedIntegerPreservesUpperXmmBytes() {
        final var sse = new AsmTarget(BITS32, Set.of(SSE));
        final var node = new AsmInstructionNode(CVTSI2SS, XMM0, EAX);
        assertEquals(SSE, AsmInstructions.resolve(node, sse).feature());
        final var lanes = AsmSimdAccess.analyze(node, sse);
        assertTrue(lanes.reads().isEmpty());
        assertEquals(java.util.Map.of(XMM0, 15), lanes.writes());
        final var conversion = effects(CVTSI2SS, XMM0, RAX);
        assertEquals(Set.of(XMM0, RAX), conversion.reads());
        assertEquals(Set.of(XMM0), conversion.writes());
        assertEquals(AsmEffects.FpuState.MXCSR, conversion.fpuState());
        assertTrue(conversion.mayTrap());
        assertTrue(effects(CVTSI2SS, XMM1, new AsmMemory(QWORD, RAX, 0)).readsMemory());
        invalid(BASE, CVTSI2SS, XMM0, EAX);
        invalid(sse, CVTSI2SS, XMM0, new AsmMemory(QWORD, EAX, 0));
        invalid(ALL, CVTSI2SS, XMM0, AX);
        invalid(ALL, CVTSI2SS, XMM0, XMM1);
        invalid(ALL, CVTSI2SS, EAX, ECX);
    }

    @Test
    void integerWidthsAndImmediateRanges() {
        effects(MOV, RAX, new AsmImmediate(Long.MAX_VALUE));
        effects(MOV, AL, new AsmImmediate(255));
        effects(MOV, AL, new AsmImmediate(-128));
        effects(ADD, RAX, new AsmImmediate(Integer.MIN_VALUE));
        invalid(ALL, MOV, AL, new AsmImmediate(256));
        invalid(ALL, MOV, AL, new AsmImmediate(-129));
        invalid(ALL, MOV, EAX, BX);
        invalid(ALL, MOV, new AsmMemory(DWORD, RAX, 8), new AsmMemory(DWORD, RBX, 0));
        invalid(ALL, MOV, new AsmMemory(QWORD, RBX, 8), new AsmImmediate(0xffff_ffffL));
        invalid(ALL, ADD, RAX, new AsmImmediate(0x8000_0000L));
        invalid(ALL, MOVZX, RAX, EAX);
        invalid(ALL, MOVSX, AX, BX);
        invalid(ALL, SHL, EAX, DL);
        invalid(ALL, CALL, EAX);
        invalid(ALL, PUSH, EAX);
        invalid(BASE, MOV, R8D, EAX);
        invalid(BASE, NOP, EAX);
        invalid(BASE, RET, new AsmImmediate(65536));
        invalid(BASE, JE, EAX);
        invalid(BASE, ADD, EAX);
    }

    @Test
    void addressEncodingAndPrefixes() {
        assertTrue(new AsmMemory(DWORD, BX, SI, 1, 16).availableIn(LEGACY));
        assertTrue(new AsmMemory(WORD, BP, DI, 1, 0).availableIn(BASE));
        assertTrue(new AsmMemory(BYTE, EAX, ECX, 8, 8).availableIn(LEGACY));
        assertFalse(new AsmMemory(BYTE, BP, BX, 1, 8).availableIn(BASE));
        assertFalse(new AsmMemory(BYTE, BP, SI, 2, 8).availableIn(BASE));
        assertFalse(new AsmMemory(BYTE, SI, 0).availableIn(ALL));
        assertFalse(new AsmMemory(BYTE, EAX, RDX, 4, 0).availableIn(ALL));
        assertFalse(new AsmMemory(DWORD, EAX, ESP, 1, 0).availableIn(BASE));
        assertFalse(new AsmMemory(DWORD, RAX, RSP, 1, 0).availableIn(ALL));
        assertTrue(new AsmMemory(DWORD, RAX, R12, 4, 0).availableIn(ALL));
        assertFalse(new AsmMemory(DWORD, AL, 0).availableIn(ALL));
        assertFalse(new AsmMemory(DWORD, XMM0, 0).availableIn(ALL));
        assertFalse(new AsmMemory(DWORD, RIP, RDX, 2, 0).availableIn(ALL));
        assertTrue(new AsmMemory(DWORD, null, RIP, null, 1, 0, DEST.symbol()).availableIn(ALL));
        assertFalse(new AsmMemory(QWORD, AsmAddressSize.BITS32, RAX, null, 1, 0, null).availableIn(ALL));
        assertThrows(IllegalArgumentException.class, () -> new AsmMemory(BYTE, EAX, ECX, 3, 0));
        invalid(ALL, MOV, AH, SPL);
        invalid(ALL, MOV, AH, new AsmMemory(BYTE, R8, 0));
        invalid(ALL, MOVZX, RAX, AH);
        effects(MOV, AH, new AsmMemory(BYTE, RAX, 0));
    }

    @Test
    void extensionsAndMemoryWidths() {
        final var sse = new AsmTarget(BITS32, Set.of(SSE));
        invalid(sse, ADDSD, XMM0, XMM1);
        invalid(sse, PXOR, XMM0, XMM1);
        invalid(sse, PXOR, MM0, MM1);
        invalid(BASE, FSIN);
        invalid(ALL, ADDSS, XMM1, new AsmMemory(QWORD, RAX, 0));
        invalid(ALL, FADD, ST2, ST1);
        invalid(ALL, FLD, new AsmMemory(OWORD, RAX, 0));
        invalid(ALL, PADDD, MM0, XMM0);
        assertEquals(MMX, AsmInstructions.resolve(new AsmInstructionNode(PADDD, MM0, MM1), ALL).feature());
        assertEquals(SSE2, AsmInstructions.resolve(new AsmInstructionNode(PADDD, XMM0, XMM1), ALL).feature());
        assertEquals(SSE, AsmInstructions.resolve(new AsmInstructionNode(MOVSS, XMM0, XMM1), sse).feature());
    }

    @Test
    void memoryEffectsDistinguishLoadStoreAndAddressCalculation() {
        final var address = new AsmMemory(DWORD, RAX, RDX, 4, 16);
        final var lea = effects(LEA, ECX, address);
        assertEquals(Set.of(RAX, RDX), lea.reads());
        assertEquals(Set.of(ECX), lea.writes());
        assertFalse(lea.readsMemory() || lea.writesMemory() || lea.mayTrap());
        final var load = effects(MOV, ECX, address);
        assertTrue(load.readsMemory() && load.mayTrap());
        assertFalse(load.writesMemory());
        final var store = effects(MOV, address, ECX);
        assertEquals(Set.of(ECX, RAX, RDX), store.reads());
        assertTrue(store.writesMemory());
        assertFalse(store.readsMemory());
        final var add = effects(ADD, address, ECX);
        assertTrue(add.readsMemory() && add.writesMemory());
    }

    @Test
    void implicitArithmeticRegistersAndFlags() {
        final var mul = effects(MUL, ECX);
        assertEquals(Set.of(EAX, ECX), mul.reads());
        assertEquals(Set.of(EAX, EDX), mul.writes());
        assertEquals(Set.of(CF, OF), mul.flagsWritten());
        assertEquals(Set.of(AF, SF, PF, ZF), mul.flagsUndefined());
        assertEquals(Set.of(AX), effects(MUL, BL).writes());
        assertEquals(Set.of(AX, BL), effects(DIV, BL).reads());
        assertEquals(Set.of(RDX, RAX, RCX), effects(IDIV, RCX).reads());
        assertTrue(effects(IDIV, RCX).mayTrap());
        assertEquals(Set.of(ECX), effects(IMUL, EAX, ECX, new AsmImmediate(2)).reads());
        assertEquals(Set.of(CF), effects(ADC, EAX, EDX).flagsRead());
        assertFalse(effects(INC, EAX).flagsWritten().contains(CF));
        assertTrue(effects(SHR, EAX, new AsmImmediate(32)).flagsWritten().isEmpty());
        assertTrue(effects(SHL, EAX, CL).flagsRead().contains(CF));
        assertTrue(effects(CMP, EAX, EBX).writes().isEmpty());
    }

    @Test
    void controlFlowAndStack() {
        assertEquals(AsmEffects.Flow.BRANCH, effects(JGE, DEST).flow());
        assertEquals(Set.of(SF, OF), effects(JGE, DEST).flagsRead());
        assertEquals(AsmEffects.Flow.JUMP, effects(JMP, RAX).flow());
        final var call = effects(CALL, new AsmMemory(QWORD, RBX, 8));
        assertEquals(AsmEffects.Flow.CALL, call.flow());
        assertTrue(call.readsMemory() && call.writesMemory());
        assertEquals(Set.of(RSP, RBX), call.reads());
        assertEquals(Set.of(RSP), call.writes());
        assertEquals(AsmEffects.Flow.RETURN, effects(RET).flow());
        assertTrue(effects(RET).readsMemory());
        assertEquals(Set.of(SP), AsmEffects.analyze(new AsmInstructionNode(RET), LEGACY).writes());
        assertEquals(Set.of(ESP), AsmEffects.analyze(new AsmInstructionNode(CALL, DEST), BASE).writes());
    }

    @Test
    void floatingStackAndSimdState() {
        assertEquals(1, effects(FLD, ST2).x87Delta());
        assertEquals(Set.of(ST0), effects(FSIN).writes());
        final var pop = effects(FADDP, ST1, ST0);
        assertEquals(Set.of(ST0, ST1), pop.reads());
        assertEquals(Set.of(ST1), pop.writes());
        assertEquals(-1, pop.x87Delta());
        assertEquals(-1, effects(FISTP, new AsmMemory(DWORD, RAX, 0)).x87Delta());
        assertEquals(AsmEffects.FpuState.MMX, effects(PXOR, MM1, MM2).fpuState());
        assertEquals(AsmEffects.FpuState.EMPTY_TAGS, effects(EMMS).fpuState());
        assertEquals(AsmEffects.FpuState.MXCSR, effects(ADDSD, XMM1, XMM2).fpuState());
        assertEquals(Set.of(XMM1, XMM2), effects(MOVSS, XMM1, XMM2).reads());
        assertEquals(Set.of(RAX), effects(MOVSS, XMM1, new AsmMemory(DWORD, RAX, 0)).reads());
        assertEquals(Set.of(XMM2), effects(MOVAPS, XMM1, XMM2).reads());
    }

    @Test
    void instructionWorksInSectionsAndBlocks() {
        final var args = new ArrayList<AsmOperand>(List.of(EAX, ECX));
        final var move = new AsmInstructionNode(MOV, args);
        args.clear();
        assertSame(move, move.withOperands(List.of(EAX, ECX)));
        assertThrows(UnsupportedOperationException.class, () -> move.operands().clear());
        final var section = new AsmSectionNode(AsmSection.TEXT,
                List.of(move, new AsmBlockNode(List.of(new AsmInstructionNode(RET)))));
        final var seen = new ArrayList<AsmOpcode>();
        section.accept(new AsmAbstractVisitor<Void, List<AsmOpcode>>() {
            @Override
            public Void visitInstructionNode(final AsmInstructionNode node, final List<AsmOpcode> context) {
                context.add(node.opcode());
                return null;
            }
        }, seen);
        assertEquals(List.of(MOV, RET), seen);
        assertSame(section, section.accept(new AsmRewriterVisitor<Void>(), null));
        final var result = (AsmSectionNode) section.accept(new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode node, final Void context) {
                return node == move ? node.withOperands(List.of(EAX, EDX)) : node;
            }
        }, null);
        assertSame(section.children().getLast(), result.children().getLast());
        assertEquals(List.of(EAX, EDX), ((AsmInstructionNode) result.children().getFirst()).operands());
    }
}

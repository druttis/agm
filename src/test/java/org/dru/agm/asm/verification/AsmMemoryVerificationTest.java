package org.dru.agm.asm.verification;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.junit.jupiter.api.Test;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmMemoryVerificationTest {
    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static AsmSequence seq(final AsmMode mode, final AsmInstructionNode... nodes) {
        return new AsmSequence(new AsmTarget(mode, Set.of()), List.of(nodes));
    }

    private static AsmSequence seq(final AsmInstructionNode... nodes) {
        return seq(AsmMode.BITS64, nodes);
    }

    private static AsmEmulator.State state(final long sp, final AsmMemoryImage memory) {
        final var regs = new ArrayList<>(Collections.nCopies(16, 0L));
        regs.set(RSP.index(), sp);
        return new AsmEmulator.State(regs, Map.of(), memory, null);
    }

    @Test
    void effectiveAddressesWrapAndLeaNeverLoads() {
        for (final var mode : AsmMode.values()) {
            final var base = switch (mode) {
                case BITS16 -> BX;
                case BITS32 -> EBX;
                case BITS64 -> RBX;
            };
            final var index = switch (mode) {
                case BITS16 -> SI;
                case BITS32 -> ESI;
                case BITS64 -> RSI;
            };
            final int scale = mode == AsmMode.BITS16 ? 1 : 4;
            final var addr = new AsmMemory(DWORD, base, index, scale, 2);
            final var a = op(MOV, base, new AsmImmediate(-1));
            final var b = op(MOV, index, new AsmImmediate(3));
            final var code = seq(mode, a, b, op(LEA, EAX, addr));
            final var expected = seq(mode, a, b, op(MOV, EAX, new AsmImmediate(1 + 3 * scale)));
            assertTrue(AsmSymbolic.equivalent(code, expected));
            final var result = AsmEmulator.run(code, state(0, AsmMemoryImage.UNMAPPED));
            assertNull(result.fault());
            assertEquals(1 + 3 * scale, result.registers().getFirst());
        }
    }

    @Test
    void littleEndianOverlappingReadAndWrite() {
        final var write = op(MOV, new AsmMemory(DWORD, RBX, 0), new AsmImmediate(0x12345678));
        final var read = op(MOV, AX, new AsmMemory(WORD, RBX, 1));
        final var p = seq(write, read);
        final var result = AsmEmulator.run(p, state(0, AsmMemoryImage.ZERO));
        assertEquals(0x3456L, result.registers().getFirst());
        assertEquals(0x78, result.memory().at(0).value());
        assertTrue(AsmSymbolic.equivalent(p, seq(write, read, op(MOV, AX, new AsmImmediate(0x3456)))));
        assertFalse(AsmSymbolic.equivalent(p, seq(write, op(MOV, AX, new AsmImmediate(0x3456)))));
    }

    @Test
    void reproduceWrongLoadAddress() {
        final var p = seq(op(MOV, EAX, new AsmMemory(DWORD, RBX, 0)));
        final var q = seq(op(MOV, EAX, new AsmMemory(DWORD, RBX, 1)));
        final var difference = AsmEmulator.compare(p, q, 123, 8).orElseThrow();
        assertEquals(difference, AsmEmulator.compare(p, q, 123, 8).orElseThrow());
        assertNotEquals(difference.original().registers(), difference.replacement().registers());
    }

    @Test
    void symbolicAddressesCanAlias() {
        final var a = op(MOV, new AsmMemory(DWORD, RBX, 0), EAX);
        final var b = op(MOV, new AsmMemory(BYTE, RCX, 0), DL);
        final var read = op(MOV, ESI, new AsmMemory(DWORD, RBX, 0));
        assertFalse(AsmSymbolic.equivalent(seq(a, b, read), seq(a, b, read, op(MOV, ESI, EAX))));
        assertTrue(AsmSymbolic.equivalent(seq(b, a, read), seq(b, a, read, op(MOV, ESI, EAX))));
    }

    @Test
    void firstDeniedByteAndAtomicStores() {
        final var image = AsmMemoryImage.UNMAPPED.map(0, new byte[]{1, 2}, false, true)
                .map(2, new byte[]{3, 4}, true, false);
        final var initial = state(0, image);
        final var address = new AsmMemory(DWORD, RAX, 0);
        final var failed = AsmEmulator.run(seq(op(MOV, address, EDX), op(INC, EAX)), initial);
        assertEquals(new AsmMemoryImage.Fault(2, true), failed.fault());
        assertEquals(initial.memory(), failed.memory());
        assertEquals(initial.registers(), failed.registers());
        assertEquals(new AsmMemoryImage.Fault(0, false),
                AsmEmulator.run(seq(op(MOV, EDX, address)), initial).fault());
    }

    @Test
    void stackOperandWidthAndPopAddressOrder() {
        final var input = state(32, AsmMemoryImage.ZERO);
        final var push = op(PUSH, new AsmImmediate(-2));
        final var pop = op(POP, new AsmMemory(QWORD, RSP, 0));
        final var result = AsmEmulator.run(seq(push, pop), input);
        assertEquals(32L, result.registers().get(RSP.index()));
        assertEquals(-2L, result.memory().load(32, 8));
        final var denied = state(32, AsmMemoryImage.UNMAPPED.map(24, new byte[8], true, true));
        final var fault = AsmEmulator.run(seq(push, pop), denied);
        assertEquals(24L, fault.registers().get(RSP.index()));
        assertEquals(new AsmMemoryImage.Fault(32, true), fault.fault());
        final var small = AsmEmulator.run(seq(op(PUSH, AX)), input);
        assertEquals(30L, small.registers().get(RSP.index()));
        final var legacy = AsmEmulator.run(seq(AsmMode.BITS16, op(PUSH, EAX)), state(0x10002, input.memory()));
        assertEquals(0x1fffeL, legacy.registers().get(RSP.index()));
        assertTrue(AsmSymbolic.equivalent(seq(op(PUSH, RSP), op(POP, RSP)), seq(), 8));
    }

    @Test
    void privateStackIsExplicitAndBounded() {
        final var p = seq(op(PUSH, RAX), op(POP, RBX));
        final var q = seq(op(MOV, RBX, RAX));
        final var input = AsmEmulator.State.random(17);
        assertFalse(AsmEmulator.equivalent(p, q, input, 0));
        assertTrue(AsmEmulator.equivalent(p, q, input, 8));
        assertFalse(AsmSymbolic.equivalent(p, q, 7));
        assertTrue(AsmSymbolic.equivalent(p, q, 8));
        assertThrows(IllegalArgumentException.class, () ->
                AsmEmulator.equivalent(p, q, state(16, AsmMemoryImage.UNMAPPED), 8));
    }

    @Test
    void verifyActualStackOptimization() {
        final var slot = new AsmMemory(QWORD, RSP, -8);
        final var p = seq(op(MOV, slot, RAX), op(MOV, slot, RAX));
        final var optimized = AsmSequence.from(AsmOptimizer.optimize(p.program(), true));
        assertEquals(1, optimized.code().size());
        assertTrue(AsmSymbolic.equivalent(p, optimized));
        assertTrue(AsmSymbolic.equivalent(p, optimized, 8));
        assertTrue(AsmEmulator.compare(p, optimized, 17, 100).isEmpty());
    }

    @Test
    void droppingReloadRequiresReadPermission() {
        final var slot = new AsmMemory(QWORD, RSP, -8);
        final var write = op(MOV, slot, RAX);
        final var p = seq(write, op(MOV, RAX, slot));
        final var q = seq(write);
        assertFalse(AsmSymbolic.equivalent(p, q));
        assertTrue(AsmSymbolic.equivalent(p, q, 8));
        final var input = state(16, AsmMemoryImage.UNMAPPED.map(8, new byte[8], false, true));
        assertFalse(AsmEmulator.equivalent(p, q, input, 0));
    }
}

package org.dru.agm.asm.x86;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumSet;
import java.util.Set;

import static org.dru.agm.asm.x86.AsmFeature.*;
import static org.dru.agm.asm.x86.AsmMode.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmTargetTest {
    @Test
    void featuresAreImmutableAndNormalized() {
        final var features = EnumSet.of(SSE2);
        final var target = new AsmTarget(BITS32, features);
        assertEquals(Set.of(SSE2), features);
        features.clear();
        assertEquals(Set.of(SSE, SSE2), target.features());
        assertEquals(target, new AsmTarget(BITS32, Set.of(SSE, SSE2)));
        assertThrows(UnsupportedOperationException.class, () -> target.features().clear());
        assertThrows(NullPointerException.class, () -> new AsmTarget(null, Set.of()));
        assertThrows(NullPointerException.class, () -> new AsmTarget(BITS16, null));
    }

    @ParameterizedTest
    @EnumSource(AsmMode.class)
    void sizes(final AsmMode mode) {
        assertEquals(mode == BITS16 ? WORD : DWORD, mode.defaultOperandSize());
        assertEquals(AsmAddressSize.valueOf(mode.name()), mode.defaultAddressSize());
        assertEquals(mode != BITS64, mode.supportsAddressSize(AsmAddressSize.BITS16));
        assertTrue(mode.supportsAddressSize(AsmAddressSize.BITS32));
        assertEquals(mode == BITS64, mode.supportsAddressSize(AsmAddressSize.BITS64));
        assertTrue(mode.supportsGprSize(DWORD));
        assertEquals(mode == BITS64, mode.supportsGprSize(QWORD));
        assertFalse(mode.supportsGprSize(OWORD));
        assertEquals(10, ST0.size().bytes());
        assertEquals(16, XMM0.size().bytes());
    }

    @ParameterizedTest
    @EnumSource(AsmMode.class)
    void registerAvailability(final AsmMode mode) {
        final var base = new AsmTarget(mode, Set.of());
        for (final var reg : Set.of(AL, AH, AX, EAX, EDI, FS))
            assertTrue(reg.availableIn(base), reg.name());
        for (final var reg : Set.of(RAX, SPL, SIL, R8B, R9W, R14D, R15, RIP, RFLAGS))
            assertEquals(mode == BITS64, reg.availableIn(base), reg.name());
        assertEquals(mode == BITS16, IP.availableIn(base));
        assertEquals(mode == BITS32, EIP.availableIn(base));
        assertFalse(ST0.availableIn(base));
        assertFalse(MM0.availableIn(base));
        assertFalse(XMM0.availableIn(base));
        assertTrue(ST7.availableIn(new AsmTarget(mode, Set.of(X87))));
        assertTrue(MM7.availableIn(new AsmTarget(mode, Set.of(MMX))));
        assertFalse(ST7.availableIn(new AsmTarget(mode, Set.of(MMX))));
        for (final var feature : Set.of(SSE, SSE2)) {
            final var target = new AsmTarget(mode, Set.of(feature));
            assertTrue(XMM7.availableIn(target));
            assertEquals(mode == BITS64, XMM8.availableIn(target));
            assertEquals(mode == BITS64, XMM15.availableIn(target));
        }
    }

    @Test
    void registerAliasingAndWrites() {
        for (final var a : AsmRegister.values()) {
            assertTrue(a.overlaps(a));
            for (final var b : AsmRegister.values())
                assertEquals(a.overlaps(b), b.overlaps(a));
        }
        assertFalse(AL.overlaps(AH));
        assertTrue(AH.overlaps(AX));
        assertTrue(AH.overlaps(RAX));
        assertFalse(AX.overlaps(BX));
        assertFalse(ST0.overlaps(ST1));
        assertTrue(MM0.overlaps(ST7));
        assertFalse(MM0.overlaps(XMM0));
        assertTrue(AX.writeCovers(AH, BITS16));
        assertFalse(AH.writeCovers(AL, BITS32));
        assertFalse(AX.writeCovers(EAX, BITS32));
        assertTrue(EAX.writeCovers(RAX, BITS64));
        assertTrue(R8D.writeCovers(R8, BITS64));
        assertFalse(R8W.writeCovers(R8, BITS64));
    }

    @Test
    void rexRestrictions() {
        for (final var reg : AsmRegister.values()) {
            assertEquals(Set.of(AH, BH, CH, DH).contains(reg), reg.forbidsRex());
            assertFalse(reg.requiresRex() && reg.forbidsRex());
        }
        assertTrue(SPL.requiresRex());
        assertTrue(R8B.requiresRex());
        assertTrue(XMM8.requiresRex());
        assertFalse(AL.requiresRex());
        assertFalse(XMM7.requiresRex());
    }
}

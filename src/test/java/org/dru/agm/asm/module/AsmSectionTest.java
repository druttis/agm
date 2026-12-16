package org.dru.agm.asm.module;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;

import static org.dru.agm.asm.module.AsmSection.*;
import static org.dru.agm.asm.module.AsmSectionFlag.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmSectionTest {
    @Test
    void standardSections() {
        assertEquals(new AsmSection(".text", Set.of(READ, EXECUTE, INITIALIZED)), TEXT);
        assertEquals(new AsmSection(".data", Set.of(READ, WRITE, INITIALIZED)), DATA);
        assertEquals(new AsmSection(".bss", Set.of(READ, WRITE, UNINITIALIZED)), BSS);
        assertEquals(new AsmSection(".rodata", Set.of(READ, INITIALIZED)), RODATA);
        assertEquals(new AsmSection(".rdata", Set.of(READ, INITIALIZED)), RDATA);
    }

    @Test
    void customSectionOwnsItsFlags() {
        final var flags = EnumSet.of(READ, INITIALIZED);
        final var section = new AsmSection(".lookup", flags);
        flags.add(WRITE);
        assertEquals(".lookup", section.name());
        assertEquals(Set.of(READ, INITIALIZED), section.flags());
        assertThrows(UnsupportedOperationException.class, () -> section.flags().clear());
    }

    @Test
    void rejectsMissingOrAmbiguousAttributes() {
        assertThrows(IllegalArgumentException.class, () -> new AsmSection(" ", DATA.flags()));
        assertThrows(IllegalArgumentException.class, () -> new AsmSection(".x", Set.of(READ)));
        assertThrows(IllegalArgumentException.class,
                () -> new AsmSection(".x", Set.of(INITIALIZED, UNINITIALIZED)));
    }
}

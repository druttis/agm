package org.dru.agm.asm.module;

import java.util.Set;

import static org.dru.agm.asm.module.AsmSectionFlag.*;

/** Section attributes independent of the object format and section contents. */
public record AsmSection(String name, Set<AsmSectionFlag> flags) {
    public static final AsmSection TEXT = new AsmSection(".text", Set.of(READ, EXECUTE, INITIALIZED));
    public static final AsmSection DATA = new AsmSection(".data", Set.of(READ, WRITE, INITIALIZED));
    public static final AsmSection RODATA = new AsmSection(".rodata", Set.of(READ, INITIALIZED));
    public static final AsmSection RDATA = new AsmSection(".rdata", RODATA.flags());
    public static final AsmSection BSS = new AsmSection(".bss", Set.of(READ, WRITE, UNINITIALIZED));

    public AsmSection {
        if (name.isBlank())
            throw new IllegalArgumentException("Empty section name");
        flags = Set.copyOf(flags);
        if (flags.contains(INITIALIZED) == flags.contains(UNINITIALIZED))
            throw new IllegalArgumentException("Expected exactly one initialization flag for " + name);
    }
}

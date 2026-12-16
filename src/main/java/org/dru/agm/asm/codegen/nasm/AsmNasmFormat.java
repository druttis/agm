package org.dru.agm.asm.codegen.nasm;

import org.dru.agm.asm.x86.AsmMode;

import java.util.Locale;

public enum AsmNasmFormat {
    BIN, WIN32, WIN64;

    public String format() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean supports(final AsmMode mode) {
        return switch (this) {
            case BIN -> true;
            case WIN32 -> mode == AsmMode.BITS32;
            case WIN64 -> mode == AsmMode.BITS64;
        };
    }
}

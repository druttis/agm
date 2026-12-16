package org.dru.agm.asm.x86;

import static org.dru.agm.asm.x86.AsmOperandSize.*;

/** Encoding mode on 386 or later. Individual instructions can override these defaults. */
public enum AsmMode {
    BITS16(WORD, AsmAddressSize.BITS16),
    BITS32(DWORD, AsmAddressSize.BITS32),
    BITS64(DWORD, AsmAddressSize.BITS64);

    private final AsmOperandSize defaultOperandSize;
    private final AsmAddressSize defaultAddressSize;

    AsmMode(final AsmOperandSize operandSize, final AsmAddressSize addressSize) {
        defaultOperandSize = operandSize;
        defaultAddressSize = addressSize;
    }

    public AsmOperandSize defaultOperandSize() {
        return defaultOperandSize;
    }

    public AsmAddressSize defaultAddressSize() {
        return defaultAddressSize;
    }

    public boolean supportsAddressSize(final AsmAddressSize size) {
        return switch (size) {
            case BITS16 -> this != BITS64;
            case BITS32 -> true;
            case BITS64 -> this == BITS64;
        };
    }

    public boolean supportsGprSize(final AsmOperandSize size) {
        return switch (size) {
            case BYTE, WORD, DWORD -> true;
            case QWORD -> this == BITS64;
            default -> false;
        };
    }
}

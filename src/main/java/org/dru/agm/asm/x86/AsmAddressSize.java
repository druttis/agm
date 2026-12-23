package org.dru.agm.asm.x86;

public enum AsmAddressSize {
    BITS16(16), BITS32(32), BITS64(64);

    private final int bits;

    AsmAddressSize(final int bits) {
        this.bits = bits;
    }

    public AsmRegister sourceIndex() {
        return switch (this) {
            case BITS16 -> AsmRegister.SI;
            case BITS32 -> AsmRegister.ESI;
            case BITS64 -> AsmRegister.RSI;
        };
    }

    public AsmRegister destinationIndex() {
        return switch (this) {
            case BITS16 -> AsmRegister.DI;
            case BITS32 -> AsmRegister.EDI;
            case BITS64 -> AsmRegister.RDI;
        };
    }

    public AsmRegister counter() {
        return switch (this) {
            case BITS16 -> AsmRegister.CX;
            case BITS32 -> AsmRegister.ECX;
            case BITS64 -> AsmRegister.RCX;
        };
    }

    public int bits() {
        return bits;
    }
}

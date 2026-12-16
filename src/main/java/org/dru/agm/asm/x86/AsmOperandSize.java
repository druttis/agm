package org.dru.agm.asm.x86;

public enum AsmOperandSize {
    BYTE(8), WORD(16), DWORD(32), QWORD(64), TWORD(80), OWORD(128);

    private final int bits;

    AsmOperandSize(final int bits) {
        this.bits = bits;
    }

    public int bits() {
        return bits;
    }

    public int bytes() {
        return bits / 8;
    }
}

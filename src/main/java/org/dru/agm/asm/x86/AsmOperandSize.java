package org.dru.agm.asm.x86;

public enum AsmOperandSize {
    BYTE(8), WORD(16), DWORD(32), QWORD(64), TWORD(80), OWORD(128), YWORD(256), ENV14(112), ENV28(224), STATE94(752), STATE108(864);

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

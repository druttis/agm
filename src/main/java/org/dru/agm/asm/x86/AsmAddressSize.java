package org.dru.agm.asm.x86;

public enum AsmAddressSize {
    BITS16(16), BITS32(32), BITS64(64);

    private final int bits;

    AsmAddressSize(final int bits) {
        this.bits = bits;
    }

    public int bits() {
        return bits;
    }
}

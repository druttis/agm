package org.dru.agm.asm.operand;

/** Integer literal. The instruction form determines the encoded width. */
public record AsmImmediate(long value) implements AsmOperand {
    public boolean fits(final int bits, final boolean signedOnly) {
        if (bits < 1 || bits > 64)
            throw new IllegalArgumentException("Invalid immediate width");
        if (bits == 64)
            return true;
        final long sign = 1L << (bits - 1);
        return value >= -sign && value <= (signedOnly ? sign - 1 : (sign - 1) * 2 + 1);
    }
}

package org.dru.agm.asm.analysis;

import java.math.BigInteger;
import java.util.OptionalLong;

/** Bit patterns for integer values. Intervals include all patterns allowed by the masks. */
public record AsmKnownBits(int width, long zeros, long ones) {
    public AsmKnownBits {
        if (width < 1 || width > 64 || (zeros & ones) != 0)
            throw new IllegalArgumentException("Invalid bit facts");
        zeros &= mask(width);
        ones &= mask(width);
    }

    static long mask(final int width) {
        return -1L >>> (64 - width);
    }

    public static AsmKnownBits constant(final int width, final long value) {
        return new AsmKnownBits(width, ~value, value);
    }

    public OptionalLong constant() {
        return (zeros | ones) == mask(width) ? OptionalLong.of(ones) : OptionalLong.empty();
    }

    public long signedMin() {
        final long sign = 1L << (width - 1);
        return (zeros & sign) != 0 ? ones : ones | -sign;
    }

    public long signedMax() {
        final long sign = 1L << (width - 1);
        return (ones & sign) != 0 ? ~zeros : ~zeros & (sign - 1);
    }

    public BigInteger unsignedMin() {
        return new BigInteger(Long.toUnsignedString(ones));
    }

    public BigInteger unsignedMax() {
        return new BigInteger(Long.toUnsignedString(~zeros & mask(width)));
    }

    AsmKnownBits join(final AsmKnownBits other) {
        return new AsmKnownBits(width, zeros & other.zeros, ones & other.ones);
    }

    AsmKnownBits extend(final int bits, final boolean signed) {
        final long high = ~mask(width);
        final long sign = 1L << (width - 1);
        return new AsmKnownBits(bits, zeros | (!signed || (zeros & sign) != 0 ? high : 0),
                ones | (signed && (ones & sign) != 0 ? high : 0));
    }
}

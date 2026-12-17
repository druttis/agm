package org.dru.agm.asm.verification;

import java.math.BigInteger;

import static java.math.BigInteger.valueOf;

/** Raw x87 encoding, including the explicit integer bit and NaN payload. */
public record AsmFloat80(int signExponent, long significand) {
    public static final AsmFloat80 ZERO = new AsmFloat80(0, 0);
    public static final AsmFloat80 ONE = new AsmFloat80(16383, Long.MIN_VALUE);
    public static final AsmFloat80 INDEFINITE = new AsmFloat80(0xffff, 0xc000000000000000L);
    static final int INVALID = 1, DENORMAL = 2, DIV_ZERO = 4, OVERFLOW = 8, UNDERFLOW = 16, INEXACT = 32;
    private static final long QUIET = 1L << 62;

    public AsmFloat80 {
        if ((signExponent & ~0xffff) != 0)
            throw new IllegalArgumentException("Expected 16 sign/exponent bits");
    }

    public int exponent() { return signExponent & 0x7fff; }
    public boolean negative() { return signExponent >= 0x8000; }
    public boolean zero() { return exponent() == 0 && significand == 0; }
    public boolean subnormal() { return exponent() == 0 && significand > 0; }
    public boolean infinite() { return exponent() == 32767 && significand == Long.MIN_VALUE; }
    public boolean nan() { return exponent() == 32767 && significand < 0 && !infinite(); }
    boolean unsupported() { return exponent() != 0 && significand >= 0; }
    boolean signaling() { return nan() && (significand & QUIET) == 0; }
    AsmFloat80 quiet() { return new AsmFloat80(signExponent, significand | QUIET); }
    public AsmFloat80 negate() { return new AsmFloat80(signExponent ^ 0x8000, significand); }

    private int scale() { return Math.max(1, exponent()) - 16383 - 63; }
    private BigInteger magnitude() {
        return significand < 0 ? valueOf(significand & Long.MAX_VALUE).setBit(63) : valueOf(significand);
    }

    static AsmFloat80 signed(final AsmFloat80 value, final boolean negative) {
        return value.negative() == negative ? value : value.negate();
    }

    private static AsmFloat80 infinity(final boolean negative) {
        return signed(new AsmFloat80(32767, Long.MIN_VALUE), negative);
    }

    public static AsmFloat80 fromLong(final long value) {
        final var abs = valueOf(value).abs();
        return value == 0 ? ZERO : signed(new AsmFloat80(16382 + abs.bitLength(),
                abs.shiftLeft(64 - abs.bitLength()).longValue()), value < 0);
    }

    public static AsmFloat80 fromDouble(final double value) {
        return decode(Double.doubleToRawLongBits(value), 53);
    }

    static AsmFloat80 decode(final long bits, final int precision) {
        final int bias = precision == 24 ? 127 : 1023;
        final int fraction = precision - 1;
        final int exp = (int) (bits >>> fraction) & (2 * bias + 1);
        final boolean negative = (bits & (precision == 24 ? 1L << 31 : Long.MIN_VALUE)) != 0;
        final long low = bits & ((1L << fraction) - 1);
        if (exp == 2 * bias + 1)
            return signed(new AsmFloat80(32767, Long.MIN_VALUE | (low << (64 - precision))), negative);
        if (exp == 0 && low == 0)
            return signed(ZERO, negative);
        final long mantissa = exp == 0 ? low : low | (1L << fraction);
        final int shift = Long.numberOfLeadingZeros(mantissa);
        return signed(new AsmFloat80(16383 + Math.max(1, exp) - bias - fraction + 63 - shift,
                mantissa << shift), negative);
    }

    record Result(AsmFloat80 value, int flags, boolean increment) {
        Result(final AsmFloat80 value, final int flags) { this(value, flags, false); }
    }

    // Round numerator / denominator * 2^scale once, with a fixed minimum quantum for subnormals.
    private static Result round(final BigInteger numerator, final BigInteger denominator, final int scale,
                                final boolean negative, final int precision, final int bias, final int rc) {
        if (numerator.signum() == 0)
            return new Result(signed(ZERO, negative), 0);
        int e = numerator.bitLength() - denominator.bitLength();
        if (numerator.shiftLeft(Math.max(0, -e)).compareTo(denominator.shiftLeft(Math.max(0, e))) < 0)
            e--;
        e += scale;
        int quantum = Math.max(e, 1 - bias) - precision + 1;
        final int shift = scale - quantum;
        final var divisor = denominator.shiftLeft(Math.max(0, -shift));
        final var qr = numerator.shiftLeft(Math.max(0, shift)).divideAndRemainder(divisor);
        final boolean inexact = qr[1].signum() != 0;
        final int half = qr[1].shiftLeft(1).compareTo(divisor);
        final boolean up = inexact && increment(rc, negative, half, qr[0].testBit(0));
        var rounded = up ? qr[0].add(BigInteger.ONE) : qr[0];
        if (rounded.bitLength() > precision) {
            rounded = rounded.shiftRight(1);
            quantum++;
        }
        if (quantum + precision - 1 > bias) {
            final boolean inf = rc == 0 || rc == (negative ? 1 : 2);
            final var max = new AsmFloat80(16383 + bias, -1L << (64 - precision));
            return new Result(inf ? infinity(negative) : signed(max, negative), OVERFLOW | INEXACT, inf);
        }
        final int flags = inexact ? INEXACT | (e < 1 - bias ? UNDERFLOW : 0) : 0;
        if (rounded.signum() == 0)
            return new Result(signed(ZERO, negative), flags, up);
        final int bits = rounded.bitLength();
        final int exp = quantum + bits - 1 + 16383;
        final var value = exp <= 0 ? new AsmFloat80(0, rounded.shiftLeft(64 - precision).longValue())
                : new AsmFloat80(exp, rounded.shiftLeft(64 - bits).longValue());
        return new Result(signed(value, negative), flags, up);
    }

    private static boolean increment(final int rc, final boolean negative, final int half, final boolean odd) {
        return switch (rc) {
            case 0 -> half > 0 || half == 0 && odd;
            case 1 -> negative;
            case 2 -> !negative;
            default -> false;
        };
    }

    record IntegerResult(long value, int flags, boolean increment) {}

    IntegerResult integer(final int width, final int rc) {
        final var invalid = new IntegerResult(1L << (width - 1), INVALID, false);
        if (unsupported() || nan() || infinite())
            return invalid;
        final var whole = magnitude().shiftLeft(scale());
        final var fraction = magnitude().subtract(whole.shiftLeft(-scale()));
        final boolean inexact = fraction.signum() != 0;
        final boolean up = inexact && increment(rc, negative(),
                fraction.shiftLeft(1).compareTo(BigInteger.ONE.shiftLeft(-scale())), whole.testBit(0));
        final var rounded = up ? whole.add(BigInteger.ONE) : whole;
        final var value = negative() ? rounded.negate() : rounded;
        if (value.bitLength() >= width)
            return invalid;
        return new IntegerResult(value.longValue(), inexact ? INEXACT : 0, up);
    }

    Result narrow(final int precision, final int rc) {
        if (unsupported())
            return new Result(INDEFINITE, INVALID);
        if (nan())
            return new Result(quiet(), signaling() ? INVALID : 0);
        if (infinite())
            return new Result(this, 0);
        return round(magnitude(), BigInteger.ONE, scale(), negative(), precision, precision == 24 ? 127 : 1023, rc);
    }

    long encode(final int precision) {
        final int bias = precision == 24 ? 127 : 1023;
        final long sign = negative() ? precision == 24 ? 1L << 31 : Long.MIN_VALUE : 0;
        if (zero())
            return sign;
        if (infinite() || nan())
            return sign | ((2L * bias + 1) << (precision - 1)) | ((significand & Long.MAX_VALUE) >>> (64 - precision));
        final int exp = exponent() - 16383 + bias;
        if (exp <= 0)
            return sign | (significand >>> (64 - precision + 1 - exp));
        return sign | ((long) exp << (precision - 1)) | ((significand & Long.MAX_VALUE) >>> (64 - precision));
    }

    static Result arithmetic(final AsmFloat80 a, final AsmFloat80 b, final char op,
                             final int precision, final int rc) {
        return arithmetic(a, b, op, precision, rc, 16383);
    }

    static Result arithmetic(final AsmFloat80 a, final AsmFloat80 b, final char op,
                             final int precision, final int rc, final int bias) {
        if (a.unsupported() || b.unsupported())
            return new Result(INDEFINITE, INVALID);
        if (a.nan() || b.nan()) {
            final int invalid = a.signaling() || b.signaling() ? INVALID : 0;
            if (!a.nan() || !b.nan())
                return new Result((a.nan() ? a : b).quiet(), invalid);
            if (a.signaling() != b.signaling())
                return new Result(a.signaling() ? b : a, invalid);
            final int cmp = Long.compareUnsigned(a.significand, b.significand);
            return new Result((cmp > 0 || cmp == 0 && !a.negative() ? a : b).quiet(), invalid);
        }
        final boolean negative = a.negative() != b.negative();
        final var x = a.magnitude();
        final var y = b.magnitude();
        if (op == '+' || op == '-') {
            final var right = op == '-' ? b.negate() : b;
            if (a.infinite() && right.infinite() && a.negative() != right.negative())
                return new Result(INDEFINITE, INVALID);
            if (a.infinite() || right.infinite())
                return new Result(a.infinite() ? a : right, 0);
            final int scale = Math.min(a.scale(), b.scale());
            final var sum = (a.negative() ? x.negate() : x).shiftLeft(a.scale() - scale)
                    .add((right.negative() ? y.negate() : y).shiftLeft(b.scale() - scale));
            final boolean sign = sum.signum() == 0
                    ? a.negative() == right.negative() ? a.negative() : rc == 1 : sum.signum() < 0;
            return round(sum.abs(), BigInteger.ONE, scale, sign, precision, bias, rc);
        }
        if (op == '*') {
            if (a.zero() && b.infinite() || a.infinite() && b.zero())
                return new Result(INDEFINITE, INVALID);
            if (a.infinite() || b.infinite())
                return new Result(infinity(negative), 0);
            return round(x.multiply(y), BigInteger.ONE, a.scale() + b.scale(), negative, precision, bias, rc);
        }
        if (a.zero() && b.zero() || a.infinite() && b.infinite())
            return new Result(INDEFINITE, INVALID);
        if (a.infinite() || b.zero())
            return new Result(infinity(negative), a.infinite() ? 0 : DIV_ZERO);
        if (b.infinite())
            return new Result(signed(ZERO, negative), 0);
        return round(x, y, a.scale() - b.scale(), negative, precision, bias, rc);
    }

    // For binary32/64 the square root of every positive finite input is normal.
    Result squareRoot(final int precision, final int rc) {
        if (zero())
            return new Result(this, 0);
        if (negative())
            return new Result(INDEFINITE, INVALID);
        if (infinite())
            return new Result(this, 0);
        final int exponent = Math.floorDiv(exponent() - 16383, 2);
        final int quantum = exponent - precision + 1;
        final int shift = scale() - 2 * quantum;
        final var radicand = magnitude().shiftLeft(Math.max(0, shift));
        final int denominatorBits = Math.max(0, -shift);
        final var root = radicand.shiftRight(denominatorBits).sqrt();
        final boolean exact = root.multiply(root).shiftLeft(denominatorBits).equals(radicand);
        final var midpoint = root.shiftLeft(1).add(BigInteger.ONE);
        final int half = radicand.shiftLeft(2).compareTo(midpoint.multiply(midpoint).shiftLeft(denominatorBits));
        final boolean up = !exact && increment(rc, false, half, root.testBit(0));
        final var result = up ? root.add(BigInteger.ONE) : root;
        final int bits = result.bitLength();
        return new Result(new AsmFloat80(16383 + quantum + bits - 1, result.shiftLeft(64 - bits).longValue()),
                exact ? 0 : INEXACT, up);
    }
}

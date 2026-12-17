package org.dru.agm.asm.verification;

import org.dru.agm.asm.instruction.AsmOpcode;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmFloat80.*;

/** A single legacy SSE/SSE2 floating-point operation, before packed exception aggregation. */
final class AsmSimdFloat {
    record Lane(long bits, int flags) {}

    private final int precision;
    private final int bias;
    private final int rc;
    private final boolean daz;
    private final boolean ftz;
    private final boolean maskUnderflow;

    AsmSimdFloat(final int width, final int mxcsr) {
        precision = width == 32 ? 24 : 53;
        bias = width == 32 ? 127 : 1023;
        rc = (mxcsr >>> 13) & 3;
        daz = (mxcsr & 64) != 0;
        ftz = (mxcsr & 0x8000) != 0;
        maskUnderflow = (mxcsr & 0x800) != 0;
    }

    private boolean tiny(final AsmFloat80 value) {
        return !value.zero() && value.exponent() < 16384 - bias;
    }

    private AsmFloat80 input(final long bits) {
        final var value = decode(bits, precision);
        return daz && tiny(value) ? signed(ZERO, value.negative()) : value;
    }

    private static int compare(final AsmFloat80 a, final AsmFloat80 b) {
        if (a.zero() && b.zero())
            return 0;
        if (a.negative() != b.negative())
            return a.negative() ? -1 : 1;
        final int exp = Integer.compare(a.exponent(), b.exponent());
        final int cmp = exp == 0 ? Long.compareUnsigned(a.significand(), b.significand()) : exp;
        return a.negative() ? -cmp : cmp;
    }

    Lane apply(final AsmOpcode op, final long left, final long right) {
        final boolean sqrt = op == SQRTSS || op == SQRTSD || op == SQRTPS || op == SQRTPD;
        final var a = sqrt ? ZERO : input(left);
        final var b = input(right);
        final boolean nan = a.nan() || b.nan();
        final boolean signaling = a.signaling() || b.signaling();
        final int denormal = tiny(a) || tiny(b) ? DENORMAL : 0;
        switch (op) {
            case COMISS, COMISD, UCOMISS, UCOMISD -> {
                if (nan)
                    return new Lane(7, signaling || op == COMISS || op == COMISD ? INVALID : 0);
                final int cmp = compare(a, b);
                return new Lane(cmp < 0 ? 1 : cmp == 0 ? 4 : 0, denormal);
            }
            case MINSS, MINSD, MINPS, MINPD, MAXSS, MAXSD, MAXPS, MAXPD -> {
                if (nan)
                    return new Lane(b.encode(precision), INVALID);
                final boolean min = op == MINSS || op == MINSD || op == MINPS || op == MINPD;
                final int cmp = compare(a, b);
                return new Lane(((min ? cmp < 0 : cmp > 0) ? a : b).encode(precision), denormal);
            }
            default -> { }
        }
        if (nan)
            return new Lane((a.nan() ? a : b).quiet().encode(precision), signaling ? INVALID : 0);
        final char operation = switch (op) {
            case SQRTSS, SQRTSD, SQRTPS, SQRTPD -> 's';
            case ADDSS, ADDSD, ADDPS, ADDPD -> '+';
            case SUBSS, SUBSD, SUBPS, SUBPD -> '-';
            case MULSS, MULSD, MULPS, MULPD -> '*';
            case DIVSS, DIVSD, DIVPS, DIVPD -> '/';
            default -> throw new IllegalArgumentException("Expected SSE arithmetic");
        };
        final var result = sqrt ? b.squareRoot(precision, rc) : arithmetic(a, b, operation, precision, rc, bias);
        int flags = result.flags();
        if ((flags & (INVALID | DIV_ZERO)) == 0)
            flags |= denormal;
        final var value = result.value();
        // Tininess is tested after rounding to the requested precision with unbounded
        // exponent. Only a carry into the smallest normal needs a second check.
        if ((flags & UNDERFLOW) != 0 && !value.zero() && !tiny(value)
                && !tiny(arithmetic(a, b, operation, precision, rc).value()))
            flags &= ~UNDERFLOW;
        if (tiny(value) || (flags & UNDERFLOW) != 0) {
            if (!maskUnderflow)
                flags |= UNDERFLOW;
            else if (ftz)
                return new Lane(signed(ZERO, value.negative()).encode(precision), flags | UNDERFLOW | INEXACT);
        }
        return new Lane(value.encode(precision), flags);
    }
}

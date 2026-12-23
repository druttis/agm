package org.dru.agm.asm.analysis;

import org.dru.agm.asm.operand.AsmMemory;
import org.dru.agm.asm.x86.*;

import java.util.Objects;

/** Compares byte ranges evaluated in the same machine state and flat address space. */
public enum AsmMemoryAlias {
    DISJOINT, SAME, PARTIAL, MAY_ALIAS;

    public static AsmMemoryAlias compare(final AsmMemory a, final AsmMemory b, final AsmTarget target) {
        if (!a.availableIn(target) || !b.availableIn(target))
            throw new IllegalArgumentException("Invalid effective address");
        if (a.disp8() || b.disp8() || !Objects.equals(a.subtract(), b.subtract())) return MAY_ALIAS;
        final var size = a.addressSizeIn(target.mode());
        if (size != b.addressSizeIn(target.mode()) || a.base() != b.base() || a.index() != b.index()
                || a.scale() != b.scale() || !Objects.equals(a.symbol(), b.symbol()))
            return MAY_ALIAS;
        return ranges(a.displacement(), a.size().bytes(), b.displacement(), b.size().bytes(), size.bits());
    }

    static AsmMemoryAlias ranges(final long a, final int bytesA, final long b, final int bytesB, final int width) {
        final long mask = AsmKnownBits.mask(width);
        final long distance = (b - a) & mask;
        if (distance == 0)
            return bytesA == bytesB ? SAME : PARTIAL;
        if (Long.compareUnsigned(distance, bytesA) >= 0
                && Long.compareUnsigned(-distance & mask, bytesB) >= 0)
            return DISJOINT;
        // A truncated effective address may wrap before the memory access itself.
        return width == 64 ? PARTIAL : MAY_ALIAS;
    }
}

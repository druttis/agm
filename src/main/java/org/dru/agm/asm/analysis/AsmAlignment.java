package org.dru.agm.asm.analysis;

import org.dru.agm.asm.operand.AsmMemory;
import org.dru.agm.asm.x86.AsmRegister;

/** Guaranteed power-of-two alignment, capped at the SSE vector width. */
public final class AsmAlignment {
    private AsmAlignment() {}

    public static int bytes(final AsmMemory address, final AsmValues.State state) {
        if (address.symbol() != null || address.base() == AsmRegister.RIP)
            return 1;
        final long base = residue(address.base(), state);
        final long index = residue(address.index(), state) * address.scale();
        return 1 << Math.min(4, Long.numberOfTrailingZeros(base | index | address.displacement()));
    }

    private static long residue(final AsmRegister reg, final AsmValues.State state) {
        if (reg == null)
            return 0;
        return state == null ? -1 : ~state.bits(reg).zeros();
    }
}

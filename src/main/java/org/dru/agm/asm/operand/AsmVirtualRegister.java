package org.dru.agm.asm.operand;

import org.dru.agm.asm.x86.AsmOperandSize;
import org.dru.agm.asm.x86.AsmRegisterFamily;

import java.util.Objects;

/** Module-scoped temporary. Allocate before validation or assembly. */
public record AsmVirtualRegister(int id, AsmOperandSize size, AsmRegisterFamily family) implements AsmOperand {
    public AsmVirtualRegister(final int id, final AsmOperandSize size) {
        this(id, size, AsmRegisterFamily.GPR);
    }

    public static AsmVirtualRegister x87(final int id) {
        return new AsmVirtualRegister(id, AsmOperandSize.TWORD, AsmRegisterFamily.X87);
    }

    public static AsmVirtualRegister xmm(final int id) {
        return new AsmVirtualRegister(id, AsmOperandSize.OWORD, AsmRegisterFamily.XMM);
    }

    public static AsmVirtualRegister mmx(final int id) {
        return new AsmVirtualRegister(id, AsmOperandSize.QWORD, AsmRegisterFamily.MMX);
    }

    public AsmVirtualRegister {
        Objects.requireNonNull(size, "size");
        final boolean valid = switch (family) {
            case GPR -> size.bits() <= 64;
            case MMX -> size == AsmOperandSize.QWORD;
            case X87 -> size == AsmOperandSize.TWORD;
            case XMM -> size == AsmOperandSize.OWORD;
            default -> false;
        };
        if (id < 0 || !valid)
            throw new IllegalArgumentException("Invalid virtual register");
    }
}

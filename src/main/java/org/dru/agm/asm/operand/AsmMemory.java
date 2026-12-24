package org.dru.agm.asm.operand;

import org.dru.agm.asm.module.AsmSymbol;
import org.dru.agm.asm.x86.*;

import java.util.Objects;

import static org.dru.agm.asm.x86.AsmRegister.*;

/** [symbol + base + index * scale + displacement]. Null components are absent.
 * A null address size is inferred from the registers or the mode default. */
public record AsmMemory(AsmOperandSize size, AsmAddressSize addressSize, AsmRegister base,
                        AsmRegister index, int scale, long displacement, AsmSymbol symbol,
                        AsmSymbol subtract, boolean disp8, boolean disp32, boolean splitDisplacement) implements AsmOperand {
    public AsmMemory(final AsmOperandSize size, final AsmAddressSize addressSize, final AsmRegister base,
                     final AsmRegister index, final int scale, final long displacement, final AsmSymbol symbol,
                     final AsmSymbol subtract, final boolean disp8) {
        this(size, addressSize, base, index, scale, displacement, symbol, subtract, disp8, false, false);
    }
    public AsmMemory(final AsmOperandSize size, final AsmAddressSize addressSize, final AsmRegister base,
                     final AsmRegister index, final int scale, final long displacement, final AsmSymbol symbol) {
        this(size, addressSize, base, index, scale, displacement, symbol, null, false);
    }

    public AsmMemory {
        Objects.requireNonNull(size, "size");
        if (scale != 1 && scale != 2 && scale != 4 && scale != 8 || index == null && scale != 1)
            throw new IllegalArgumentException("Invalid index scale");
    }

    public AsmMemory(final AsmOperandSize size, final AsmRegister base, final long displacement) {
        this(size, null, base, null, 1, displacement, null);
    }

    public AsmMemory(final AsmOperandSize size, final AsmRegister base, final AsmRegister index,
                     final int scale, final long displacement) {
        this(size, null, base, index, scale, displacement, null);
    }

    public AsmAddressSize addressSizeIn(final AsmMode mode) {
        if (addressSize != null)
            return addressSize;
        final var reg = base != null ? base : index;
        if (reg == null)
            return mode.defaultAddressSize();
        return switch (reg.size()) {
            case WORD -> AsmAddressSize.BITS16;
            case DWORD -> AsmAddressSize.BITS32;
            case QWORD -> AsmAddressSize.BITS64;
            default -> throw new IllegalArgumentException("Invalid address register: " + reg);
        };
    }

    public boolean requiresRex() {
        return base != null && base.requiresRex() || index != null && index.requiresRex();
    }

    private static boolean addressRegister(final AsmRegister reg, final AsmTarget target) {
        return reg == null || reg.family() == AsmRegisterFamily.GPR
                && reg.size() != AsmOperandSize.BYTE && reg.availableIn(target);
    }

    public boolean availableIn(final AsmTarget target) {
        if (disp32 && (base == null || base == RIP || addressSizeIn(target.mode()) == AsmAddressSize.BITS16)) return false;
        if (subtract != null && (base == null || symbol == null)
                || disp8 && (disp32 || base == null || addressSizeIn(target.mode()) != AsmAddressSize.BITS16
                || symbol == null && (byte) displacement != displacement)) return false;
        if (base == RIP)
            return target.mode() == AsmMode.BITS64 && index == null
                    && addressSizeIn(target.mode()) == AsmAddressSize.BITS64
                    && displacement == (int) displacement;
        if (!addressRegister(base, target) || !addressRegister(index, target))
            return false;
        final var width = addressSizeIn(target.mode());
        if (!target.mode().supportsAddressSize(width)
                || base != null && base.size().bits() != width.bits()
                || index != null && index.size().bits() != width.bits())
            return false;
        if (width == AsmAddressSize.BITS16) {
            if (scale != 1 || displacement < Short.MIN_VALUE || displacement > 0xffff)
                return false;
            if (base == null || index == null) {
                final var reg = base != null ? base : index;
                return reg == null || reg == BX || reg == BP || reg == SI || reg == DI;
            }
            return (base == BX || base == BP) && (index == SI || index == DI)
                    || (index == BX || index == BP) && (base == SI || base == DI);
        }
        return index != ESP && index != RSP && displacement >= Integer.MIN_VALUE
                && displacement <= (width == AsmAddressSize.BITS64 ? Integer.MAX_VALUE : 0xffff_ffffL);
    }
}

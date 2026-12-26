package org.dru.agm.asm.instruction;

import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import static org.dru.agm.asm.x86.AsmRegisterFamily.*;

/** Size describes the encoded operand width where the kind permits multiple widths. */
public record AsmOperandSpec(Kind kind, AsmOperandSize size, AsmAccess access) {
    public enum Kind {
        GPR_REG, MEM, ADDRESS, IMM, SIGNED_IMM, COUNT, SYMBOL, ST, TOP, MM, VECTOR, WIDE, SEG, SEG_DEST, ACC8, ACC16, PORT
    }

    boolean matches(final AsmOperand operand) {
        return switch (kind) {
            case GPR_REG -> operand instanceof AsmRegister r && r.family() == GPR && r.size() == size;
            case MEM -> operand instanceof AsmMemory m && m.size() == size;
            case ADDRESS -> operand instanceof AsmMemory;
            case IMM, SIGNED_IMM -> operand instanceof AsmDifference
                    || operand instanceof AsmImmediate i && i.fits(size.bits(), kind == Kind.SIGNED_IMM);
            case COUNT -> operand == AsmRegister.CL;
            case SYMBOL -> operand instanceof AsmSymbolReference;
            case ST -> operand instanceof AsmRegister r && r.family() == X87;
            case TOP -> operand == AsmRegister.ST0;
            case MM -> operand instanceof AsmRegister r && r.family() == MMX;
            case VECTOR -> operand instanceof AsmRegister r && r.family() == XMM && r.size() == AsmOperandSize.OWORD;
            case WIDE -> operand instanceof AsmRegister r && r.family() == XMM && r.size() == AsmOperandSize.YWORD;
            case SEG, SEG_DEST -> operand instanceof AsmRegister r && r.family() == SEGMENT
                    && (kind == Kind.SEG || r != AsmRegister.CS);
            case ACC8 -> operand == AsmRegister.AL;
            case ACC16 -> operand == AsmRegister.AX;
            case PORT -> operand == AsmRegister.DX;
        };
    }
}

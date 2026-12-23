package org.dru.agm.asm.x86;

import org.dru.agm.asm.operand.AsmOperand;

import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegisterFamily.*;

/** Register views, including implicit processor state. Index is local to a family. */
public enum AsmRegister implements AsmOperand {
    AL(GPR, 0, BYTE), AH(GPR, 0, BYTE, 8), AX(GPR, 0, WORD), EAX(GPR, 0, DWORD), RAX(GPR, 0, QWORD),
    CL(GPR, 1, BYTE), CH(GPR, 1, BYTE, 8), CX(GPR, 1, WORD), ECX(GPR, 1, DWORD), RCX(GPR, 1, QWORD),
    DL(GPR, 2, BYTE), DH(GPR, 2, BYTE, 8), DX(GPR, 2, WORD), EDX(GPR, 2, DWORD), RDX(GPR, 2, QWORD),
    BL(GPR, 3, BYTE), BH(GPR, 3, BYTE, 8), BX(GPR, 3, WORD), EBX(GPR, 3, DWORD), RBX(GPR, 3, QWORD),
    SPL(GPR, 4, BYTE), SP(GPR, 4, WORD), ESP(GPR, 4, DWORD), RSP(GPR, 4, QWORD),
    BPL(GPR, 5, BYTE), BP(GPR, 5, WORD), EBP(GPR, 5, DWORD), RBP(GPR, 5, QWORD),
    SIL(GPR, 6, BYTE), SI(GPR, 6, WORD), ESI(GPR, 6, DWORD), RSI(GPR, 6, QWORD),
    DIL(GPR, 7, BYTE), DI(GPR, 7, WORD), EDI(GPR, 7, DWORD), RDI(GPR, 7, QWORD),
    R8B(GPR, 8, BYTE), R8W(GPR, 8, WORD), R8D(GPR, 8, DWORD), R8(GPR, 8, QWORD),
    R9B(GPR, 9, BYTE), R9W(GPR, 9, WORD), R9D(GPR, 9, DWORD), R9(GPR, 9, QWORD),
    R10B(GPR, 10, BYTE), R10W(GPR, 10, WORD), R10D(GPR, 10, DWORD), R10(GPR, 10, QWORD),
    R11B(GPR, 11, BYTE), R11W(GPR, 11, WORD), R11D(GPR, 11, DWORD), R11(GPR, 11, QWORD),
    R12B(GPR, 12, BYTE), R12W(GPR, 12, WORD), R12D(GPR, 12, DWORD), R12(GPR, 12, QWORD),
    R13B(GPR, 13, BYTE), R13W(GPR, 13, WORD), R13D(GPR, 13, DWORD), R13(GPR, 13, QWORD),
    R14B(GPR, 14, BYTE), R14W(GPR, 14, WORD), R14D(GPR, 14, DWORD), R14(GPR, 14, QWORD),
    R15B(GPR, 15, BYTE), R15W(GPR, 15, WORD), R15D(GPR, 15, DWORD), R15(GPR, 15, QWORD),
    ES(SEGMENT, 0, WORD), CS(SEGMENT, 1, WORD), SS(SEGMENT, 2, WORD),
    DS(SEGMENT, 3, WORD), FS(SEGMENT, 4, WORD), GS(SEGMENT, 5, WORD),
    IP(INSTRUCTION_POINTER, 0, WORD), EIP(INSTRUCTION_POINTER, 0, DWORD), RIP(INSTRUCTION_POINTER, 0, QWORD),
    FLAGS(AsmRegisterFamily.FLAGS, 0, WORD), EFLAGS(AsmRegisterFamily.FLAGS, 0, DWORD), RFLAGS(AsmRegisterFamily.FLAGS, 0, QWORD),
    ST0(X87, 0, TWORD), ST1(X87, 1, TWORD), ST2(X87, 2, TWORD), ST3(X87, 3, TWORD),
    ST4(X87, 4, TWORD), ST5(X87, 5, TWORD), ST6(X87, 6, TWORD), ST7(X87, 7, TWORD),
    MM0(MMX, 0, QWORD), MM1(MMX, 1, QWORD), MM2(MMX, 2, QWORD), MM3(MMX, 3, QWORD),
    MM4(MMX, 4, QWORD), MM5(MMX, 5, QWORD), MM6(MMX, 6, QWORD), MM7(MMX, 7, QWORD),
    XMM0(XMM, 0, OWORD), XMM1(XMM, 1, OWORD), XMM2(XMM, 2, OWORD), XMM3(XMM, 3, OWORD),
    XMM4(XMM, 4, OWORD), XMM5(XMM, 5, OWORD), XMM6(XMM, 6, OWORD), XMM7(XMM, 7, OWORD),
    XMM8(XMM, 8, OWORD), XMM9(XMM, 9, OWORD), XMM10(XMM, 10, OWORD), XMM11(XMM, 11, OWORD),
    XMM12(XMM, 12, OWORD), XMM13(XMM, 13, OWORD), XMM14(XMM, 14, OWORD), XMM15(XMM, 15, OWORD),
    YMM0(XMM, 0, YWORD), YMM1(XMM, 1, YWORD), YMM2(XMM, 2, YWORD), YMM3(XMM, 3, YWORD),
    YMM4(XMM, 4, YWORD), YMM5(XMM, 5, YWORD), YMM6(XMM, 6, YWORD), YMM7(XMM, 7, YWORD),
    YMM8(XMM, 8, YWORD), YMM9(XMM, 9, YWORD), YMM10(XMM, 10, YWORD), YMM11(XMM, 11, YWORD),
    YMM12(XMM, 12, YWORD), YMM13(XMM, 13, YWORD), YMM14(XMM, 14, YWORD), YMM15(XMM, 15, YWORD);

    private final AsmRegisterFamily family;
    private final int index;
    private final AsmOperandSize size;
    private final int bitOffset;

    AsmRegister(final AsmRegisterFamily family, final int index, final AsmOperandSize size) {
        this(family, index, size, 0);
    }

    AsmRegister(final AsmRegisterFamily family, final int index, final AsmOperandSize size, final int bitOffset) {
        this.family = family;
        this.index = index;
        this.size = size;
        this.bitOffset = bitOffset;
    }

    public AsmRegisterFamily family() {
        return family;
    }

    public int index() {
        return index;
    }

    public AsmOperandSize size() {
        return size;
    }

    public int bitOffset() {
        return bitOffset;
    }

    /** Availability alone does not imply a legal operand for a particular opcode. */
    public boolean availableIn(final AsmTarget target) {
        final var mode = target.mode();
        return switch (family) {
            case GPR -> mode.supportsGprSize(size) && (!requiresRex() || mode == AsmMode.BITS64);
            case SEGMENT -> true;
            case FLAGS, INSTRUCTION_POINTER -> size.bits() == mode.defaultAddressSize().bits();
            case X87 -> target.supports(AsmFeature.X87);
            case MMX -> target.supports(AsmFeature.MMX);
            case XMM -> target.supports(size == YWORD ? AsmFeature.AVX : AsmFeature.SSE) && (index < 8 || mode == AsmMode.BITS64);
        };
    }

    /** REX required by register selection alone. The opcode can additionally require REX.W. */
    public boolean requiresRex() {
        return switch (family) {
            case GPR -> index >= 8 || size == BYTE && index >= 4;
            case XMM -> index >= 8;
            default -> false;
        };
    }

    public boolean forbidsRex() {
        return bitOffset == 8;
    }

    /** Conservative across x87 and MMX because the current x87 TOP is unknown. */
    public boolean overlaps(final AsmRegister other) {
        if (family != other.family)
            return family == X87 && other.family == MMX || family == MMX && other.family == X87;
        return index == other.index && bitOffset < other.bitOffset + other.size.bits()
                && other.bitOffset < bitOffset + size.bits();
    }

    /** A 32-bit GPR write in long mode also clears the upper half. */
    public boolean writeCovers(final AsmRegister other, final AsmMode mode) {
        if (family != other.family || index != other.index)
            return false;
        final int written = family == GPR && size == DWORD && mode == AsmMode.BITS64 ? 64 : size.bits();
        return bitOffset <= other.bitOffset && bitOffset + written >= other.bitOffset + other.size.bits();
    }
}

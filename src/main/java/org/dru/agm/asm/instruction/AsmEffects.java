package org.dru.agm.asm.instruction;

import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.EnumSet;
import java.util.Set;

import static org.dru.agm.asm.instruction.AsmEffects.Flag.*;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

/**
 * Machine effects on normal execution. Register indices for x87 writes refer to the
 * stack before a pop, and to the new top for a push. Calls describe the transfer
 * itself. Treat callees as barriers until their ABI or effects are known.
 */
public record AsmEffects(Set<AsmRegister> reads, Set<AsmRegister> writes,
                         Set<Flag> flagsRead, Set<Flag> flagsWritten, Set<Flag> flagsUndefined,
                         boolean readsMemory, boolean writesMemory, Flow flow, int x87Delta,
                         FpuState fpuState, boolean mayTrap) {
    public enum Flag { CF, PF, AF, ZF, SF, OF, DF }
    public static final Set<Flag> ARITHMETIC = Set.of(CF, PF, AF, ZF, SF, OF);
    public enum Flow { NEXT, BRANCH, JUMP, CALL, RETURN }
    public enum FpuState {
        NONE, X87, X87_RESET, X87_RESTORE, X87_REMAP, X87_CONDITIONAL_PUSH, MMX, EMPTY_TAGS, MXCSR;

        public boolean x87() {
            return this == X87 || this == X87_RESET || this == X87_RESTORE
                    || this == X87_REMAP || this == X87_CONDITIONAL_PUSH;
        }
    }

    public AsmEffects {
        reads = Set.copyOf(reads);
        writes = Set.copyOf(writes);
        flagsRead = Set.copyOf(flagsRead);
        flagsWritten = Set.copyOf(flagsWritten);
        flagsUndefined = Set.copyOf(flagsUndefined);
    }

    public static AsmEffects analyze(final AsmInstructionNode node, final AsmTarget target) {
        return analyze(node, target, true);
    }

    /** Fixed machine operands only, independent of the register choices of an allocator. */
    public static AsmEffects implicitOnly(final AsmInstructionNode node, final AsmTarget target) {
        return analyze(node, target, false);
    }

    private static AsmEffects analyze(final AsmInstructionNode node, final AsmTarget target, final boolean explicit) {
        final var form = AsmInstructions.resolve(node, target);
        final var state = new Builder();
        if (explicit)
            for (int i = 0; i < form.operands().size(); i++)
                state.operand(node.operands().get(i), form.operands().get(i).access());
        state.implicit(node, form, target.mode());
        return state.finish();
    }

    private static final class Builder {
        private final EnumSet<AsmRegister> reads = EnumSet.noneOf(AsmRegister.class);
        private final EnumSet<AsmRegister> writes = EnumSet.noneOf(AsmRegister.class);
        private final EnumSet<Flag> used = EnumSet.noneOf(Flag.class);
        private final EnumSet<Flag> defined = EnumSet.noneOf(Flag.class);
        private final EnumSet<Flag> undefined = EnumSet.noneOf(Flag.class);
        private boolean load;
        private boolean store;
        private boolean trap;
        private Flow flow = Flow.NEXT;
        private FpuState fpu = FpuState.NONE;
        private int delta;

        private AsmEffects finish() {
            return new AsmEffects(reads, writes, used, defined, undefined, load, store, flow,
                    delta, fpu, trap || load || store);
        }

        private void operand(final AsmOperand operand, final AsmAccess access) {
            final boolean read = access == AsmAccess.READ || access == AsmAccess.READ_WRITE;
            final boolean write = access == AsmAccess.WRITE || access == AsmAccess.READ_WRITE;
            if (operand instanceof AsmRegister r) {
                if (read)
                    reads.add(r);
                if (write)
                    writes.add(r);
            } else if (operand instanceof AsmMemory m) {
                if (m.base() != null)
                    reads.add(m.base());
                if (m.index() != null)
                    reads.add(m.index());
                load |= read;
                store |= write;
            }
        }

        private void stack(final AsmMode mode, final boolean push) {
            final var sp = switch (mode) {
                case BITS16 -> SP;
                case BITS32 -> ESP;
                case BITS64 -> RSP;
            };
            reads.add(sp);
            writes.add(sp);
            store |= push;
            load |= !push;
        }

        private void product(final AsmOpcode op, final AsmForm form) {
            final boolean division = op == DIV || op == IDIV;
            if (division) {
                trap = true;
                undefined.addAll(ARITHMETIC);
            } else {
                defined.addAll(EnumSet.of(CF, OF));
                undefined.addAll(EnumSet.of(PF, AF, ZF, SF));
            }
            if (form.operands().size() != 1)
                return;
            final var size = form.operands().getFirst().size();
            if (size == AsmOperandSize.BYTE) {
                reads.add(division ? AX : AL);
                writes.add(AX);
                return;
            }
            final var lo = switch (size) {
                case WORD -> AX;
                case DWORD -> EAX;
                case QWORD -> RAX;
                default -> throw new AssertionError(size);
            };
            final var hi = switch (size) {
                case WORD -> DX;
                case DWORD -> EDX;
                case QWORD -> RDX;
                default -> throw new AssertionError(size);
            };
            reads.add(lo);
            if (division)
                reads.add(hi);
            writes.add(lo);
            writes.add(hi);
        }

        private void shift(final AsmInstructionNode node, final AsmForm form) {
            final var size = form.operands().getFirst().size();
            final var op = node.opcode();
            final boolean carry = op == RCL || op == RCR;
            final boolean rotate = op == ROL || op == ROR || carry;
            final boolean doubleShift = op == SHLD || op == SHRD;
            final int count = node.operands().getLast() instanceof AsmImmediate i
                    ? (int) i.value() & (size == AsmOperandSize.QWORD ? 63 : 31) : -1;
            if (count == 0 || carry && count % (size.bits() + 1) == 0) return;
            if (carry) used.add(CF);
            if (doubleShift && (count > size.bits() || count == -1 && size.bits() == 16)) {
                undefined.addAll(ARITHMETIC);
                if (count == -1) used.addAll(ARITHMETIC);
                return;
            }
            if (!rotate) {
                defined.addAll(EnumSet.of(SF, ZF, PF));
                undefined.add(AF);
            }
            if (!rotate && !doubleShift && op != SAR && (count >= size.bits() || count == -1 && size.bits() < 32))
                undefined.add(CF);
            else
                defined.add(CF);
            if (count == 1)
                defined.add(OF);
            else
                undefined.add(OF);
            // CL can be zero, so the previous flags can survive.
            if (count == -1) {
                used.addAll(defined);
                used.addAll(undefined);
            }
        }

        private void string(final AsmStringOperation operation, final AsmAddressSize address, final boolean repeated) {
            used.add(DF);
            if (operation.sourceIndex()) writes.add(address.sourceIndex());
            if (operation.destinationIndex()) writes.add(address.destinationIndex());
            if (repeated) writes.add(address.counter());
            reads.addAll(writes);
            load = operation.sourceIndex() || operation.compares();
            switch (operation.kind()) {
                case MOVS -> store = true;
                case LODS -> writes.add(operation.accumulator());
                case STOS -> {
                    reads.add(operation.accumulator());
                    store = true;
                }
                case CMPS, SCAS -> {
                    if (operation.kind() == AsmStringOperation.Kind.SCAS) reads.add(operation.accumulator());
                    defined.addAll(ARITHMETIC);
                    if (repeated) used.addAll(ARITHMETIC); // Zero count preserves all flags.
                }
                case INS, OUTS -> {
                    reads.add(DX);
                    store = operation.kind() == AsmStringOperation.Kind.INS;
                    trap = true;
                }
            }
        }

        private void implicit(final AsmInstructionNode node, final AsmForm form, final AsmMode mode) {
            final var op = node.opcode();
            final var address = node.implicitAddressSizeIn(mode);
            final var string = AsmStringOperation.of(op);
            if (string != null && node.operands().isEmpty()) {
                string(string, address, op.repeated());
                return;
            }
            if (form.feature() == AsmFeature.X87) {
                fpu = FpuState.X87;
                trap = true;
            } else if (form.feature() == AsmFeature.MMX) {
                fpu = FpuState.MMX;
                trap = true;
            }
            switch (op) {
                case ADD, ADC, SUB, SBB, NEG, CMP -> {
                    if (op == ADC || op == SBB)
                        used.add(CF);
                    defined.addAll(ARITHMETIC);
                }
                case INC, DEC -> defined.addAll(EnumSet.complementOf(EnumSet.of(CF, DF)));
                case AND, OR, XOR, TEST -> {
                    defined.addAll(EnumSet.complementOf(EnumSet.of(AF, DF)));
                    undefined.add(AF);
                }
                case MUL, IMUL, DIV, IDIV -> product(op, form);
                case SHL, SAL, SHR, SAR, SHLD, SHRD, ROL, ROR, RCL, RCR -> shift(node, form);
                case CLD, STD -> defined.add(DF);
                case CLC, STC, CMC -> {
                    if (op == CMC)
                        used.add(CF);
                    defined.add(CF);
                }
                case INT, IRET -> {
                    trap = load = store = true;
                    used.addAll(EnumSet.allOf(Flag.class));
                    defined.addAll(EnumSet.allOf(Flag.class));
                    reads.addAll(EnumSet.allOf(AsmRegister.class));
                    writes.addAll(reads);
                    flow = op == INT ? Flow.CALL : Flow.RETURN;
                }
                case PUSHA, POPA -> {
                    stack(mode, op == PUSHA);
                    (op == PUSHA ? reads : writes).addAll(EnumSet.of(AX, BX, CX, DX, SI, DI, BP));
                }
                case IN, OUT -> trap = true;
                case SALC -> {
                    used.add(CF);
                    writes.add(AL);
                }
                case AAM -> {
                    reads.add(AL);
                    writes.add(AX);
                    defined.addAll(EnumSet.of(SF, ZF, PF));
                    undefined.addAll(EnumSet.of(CF, OF, AF));
                    trap = true;
                }
                case SAHF -> {
                    reads.add(AH);
                    defined.addAll(EnumSet.of(SF, ZF, AF, PF, CF));
                }
                case PUSHF, PUSHFD, PUSHFQ -> {
                    stack(mode, true);
                    used.addAll(EnumSet.allOf(Flag.class));
                }
                case POPF, POPFD, POPFQ -> {
                    stack(mode, false);
                    defined.addAll(EnumSet.allOf(Flag.class));
                    trap = true;
                }
                case JMP_SECTION -> flow = Flow.JUMP;
                case FCOM, FUCOM, FICOM, FTST, FXAM -> reads.add(ST0);
                case FCOMP, FUCOMP, FICOMP -> {
                    reads.add(ST0);
                    delta = -1;
                }
                case FCOMPP, FUCOMPP -> {
                    reads.add(ST0);
                    reads.add(ST1);
                    delta = -2;
                }
                case FFREE, FFREEP, FINCSTP, FDECSTP, FLDENV -> {
                    // TOP rotations and non-contiguous tags invalidate a dense stack model.
                    fpu = FpuState.X87_REMAP;
                    if (op == FFREEP) delta = -1;
                    if (op == FINCSTP || op == FDECSTP || op == FLDENV) {
                        reads.addAll(EnumSet.range(ST0, ST7));
                        writes.addAll(EnumSet.range(ST0, ST7));
                    }
                }
                case FPTAN, FSINCOS, FXTRACT -> {
                    reads.add(ST0);
                    writes.add(ST0);
                    writes.add(ST1);
                    if (op == FXTRACT) delta = 1;
                    else fpu = FpuState.X87_CONDITIONAL_PUSH; // C2 set leaves ST0 unchanged
                }
                case FCLEX, FNCLEX, FWAIT, FDISI, FENI, FNDISI, FNENI, FSETPM,
                     FNSTENV, FNSTCW, FNSTSW -> { }
                case FSTENV, FSTCW, FLDCW, FSTSW, FNOP, PCMPEQW, PINSRQ, VINSERTI128 -> { }
                case CPUID -> {
                    reads.addAll(Set.of(EAX, ECX));
                    writes.addAll(Set.of(EAX, EBX, ECX, EDX));
                    trap = true;
                }
                case XGETBV -> {
                    reads.add(ECX);
                    writes.addAll(Set.of(EAX, EDX));
                    trap = true;
                }
                case BSR, TZCNT -> {
                    defined.add(ZF);
                    if (op == TZCNT) defined.add(CF);
                    undefined.addAll(ARITHMETIC);
                    undefined.removeAll(defined);
                }
                case FEMMS -> fpu = FpuState.EMPTY_TAGS;
                case PFADD, PFMUL, PFSUB, PFSUBR, PI2FD -> { fpu = FpuState.MMX; trap = true; }
                case CVTPI2PS, CVTPS2PI -> { fpu = FpuState.MXCSR; trap = true; }
                case PMOVMSKB -> {
                    if (form.operands().getLast().kind() == AsmOperandSpec.Kind.MM) fpu = FpuState.MMX;
                }
                case MOVHLPS, MOVLHPS, MOVLPS, MOVNTDQ, PEXTRW, PREFETCH, PREFETCHNTA, SFENCE, BSWAP -> { }
                case VZEROUPPER -> {
                    for (int i = 0; i < (mode == AsmMode.BITS64 ? 16 : 8); i++) {
                        reads.add(AsmRegister.valueOf("XMM" + i));
                        writes.add(AsmRegister.valueOf("YMM" + i));
                    }
                }
                case VMOVDQU, VEXTRACTI128, VMOVD, VMOVDQA, VMOVNTDQ, VMOVQ, VPABSW, VPACKSSDW, VPACKSSWB, VPACKUSWB,
                     VPADDB, VPADDD, VPADDW, VPALIGNR, VPAND, VPCMPEQB, VPCMPEQW, VPERM2I128, VPERMQ, VPMADDWD,
                     VPMOVZXBW, VPMULHUW, VPMULHW, VPMULLW, VPOR, VPSHUFD, VPSIGNW, VPSLLDQ, VPSLLW, VPSRAD,
                     VPSRAW, VPSRLD, VPSRLDQ, VPSRLW, VPSUBD, VPSUBW, VPUNPCKHBW, VPUNPCKHDQ, VPUNPCKHQDQ,
                     VPUNPCKHWD, VPUNPCKLBW, VPUNPCKLDQ, VPUNPCKLQDQ, VPUNPCKLWD, VPXOR -> {
                    if (node.operands().getFirst() instanceof AsmRegister r && r.size() == AsmOperandSize.OWORD)
                        writes.add(AsmRegister.valueOf("YMM" + r.index()));
                }
                case PUSHAD, POPAD -> {
                    stack(mode, op == PUSHAD);
                    (op == PUSHAD ? reads : writes).addAll(EnumSet.of(EAX, EBX, ECX, EDX, ESI, EDI, EBP));
                }
                case XLATB -> {
                    reads.add(AL);
                    reads.add(switch (address) {
                        case BITS16 -> BX;
                        case BITS32 -> EBX;
                        case BITS64 -> RBX;
                    });
                    writes.add(AL);
                    load = true;
                }
                case BT -> {
                    defined.add(CF);
                    undefined.addAll(EnumSet.of(OF, SF, AF, PF));
                }
                case LOOP, LOOPE, LOOPNE -> {
                    reads.add(address.counter());
                    writes.add(address.counter());
                    flow = Flow.BRANCH;
                    if (op != LOOP) used.add(ZF);
                }
                case FCMOVB, FCMOVNB -> used.add(CF);
                case FCMOVE, FCMOVNE -> used.add(ZF);
                case FCMOVU, FCMOVNU -> used.add(PF);
                case FCMOVBE, FCMOVNBE -> used.addAll(EnumSet.of(CF, ZF));
                case PUSH, POP -> stack(mode, op == PUSH);
                case JMP -> flow = Flow.JUMP;
                case CALL -> {
                    flow = Flow.CALL;
                    stack(mode, true);
                }
                case RET -> {
                    flow = Flow.RETURN;
                    stack(mode, false);
                }
                case JE, JNE, JZ, JNZ -> branch(ZF);
                case SETE, CMOVE, SETZ, CMOVZ, SETNE, CMOVNE, SETNZ, CMOVNZ -> used.add(ZF);
                case SETB, CMOVB, SETC, CMOVC, SETNAE, CMOVNAE, SETAE, CMOVAE, SETNB, CMOVNB, SETNC, CMOVNC -> used.add(CF);
                case SETA, CMOVA, SETNBE, CMOVNBE, SETBE, CMOVBE, SETNA, CMOVNA -> used.addAll(EnumSet.of(CF, ZF));
                case SETL, CMOVL, SETNGE, CMOVNGE, SETGE, CMOVGE, SETNL, CMOVNL -> used.addAll(EnumSet.of(SF, OF));
                case SETG, CMOVG, SETNLE, CMOVNLE, SETLE, CMOVLE, SETNG, CMOVNG -> used.addAll(EnumSet.of(ZF, SF, OF));
                case SETO, CMOVO, SETNO, CMOVNO -> used.add(OF);
                case SETS, CMOVS, SETNS, CMOVNS -> used.add(SF);
                case SETP, CMOVP, SETPE, CMOVPE, SETNP, CMOVNP, SETPO, CMOVPO -> used.add(PF);
                case JA, JBE -> branch(CF, ZF);
                case JC, JNC, JB, JAE -> branch(CF);
                case JO, JNO -> branch(OF);
                case JS, JNS -> branch(SF);
                case JP, JNP -> branch(PF);
                case JL, JGE -> branch(SF, OF);
                case JG, JLE -> branch(ZF, SF, OF);
                case FLD, FILD, FBLD, FLDL2T, FLDLG2, FLD1, FLDZ, FLDPI, FLDL2E, FLDLN2 -> {
                    delta = 1;
                    writes.add(ST0);
                }
                case FST, FIST, FSTP, FISTP, FISTTP, FBSTP -> {
                    reads.add(ST0);
                    if (op != FST && op != FIST)
                        delta = -1;
                }
                case FIADD, FISUB, FISUBR, FIMUL, FIDIV, FIDIVR, FXCH, FABS, FCHS, FSQRT, FSIN, FCOS, FRNDINT, F2XM1,
                     FADD, FSUB, FSUBR, FMUL, FDIV, FDIVR, FPREM, FPREM1, FSCALE -> {
                    if (form.operands().size() < 2) {
                        reads.add(ST0);
                        writes.add(ST0);
                    }
                    if (op == FSCALE || op == FPREM || op == FPREM1)
                        reads.add(ST1);
                }
                case FADDP, FSUBP, FSUBRP, FMULP, FDIVP, FDIVRP -> delta = -1;
                case FPATAN, FYL2X, FYL2XP1 -> {
                    reads.add(ST0);
                    reads.add(ST1);
                    writes.add(ST1);
                    delta = -1;
                }
                case FCOMI, FCOMIP, FUCOMI, FUCOMIP -> {
                    defined.addAll(ARITHMETIC);
                    if (op == FUCOMIP || op == FCOMIP)
                        delta = -1;
                }
                case FSAVE, FNSAVE, FRSTOR -> {
                    if (op != FRSTOR) reads.addAll(EnumSet.range(ST0, ST7));
                    writes.addAll(EnumSet.range(ST0, ST7));
                    fpu = op == FRSTOR ? FpuState.X87_RESTORE : FpuState.X87_RESET;
                }
                case FINIT, FNINIT -> fpu = FpuState.X87_RESET;
                case EMMS -> fpu = FpuState.EMPTY_TAGS;
                case ADDSS, SUBSS, MULSS, DIVSS, MINSS, MAXSS, SQRTSS, ADDPS, SUBPS, MULPS, DIVPS,
                     MINPS, MAXPS, SQRTPS, ADDSD, SUBSD, MULSD, DIVSD, MINSD, MAXSD, SQRTSD,
                     ADDPD, SUBPD, MULPD, DIVPD, MINPD, MAXPD, SQRTPD, UCOMISS, COMISS, UCOMISD, COMISD -> {
                    fpu = FpuState.MXCSR;
                    trap = true;
                    if (op == COMISS || op == UCOMISS || op == COMISD || op == UCOMISD)
                        defined.addAll(ARITHMETIC);
                }
                case CVTSI2SS, CVTDQ2PS, CVTPS2DQ -> {
                    fpu = FpuState.MXCSR;
                    trap = true;
                }
                case PACKSSDW, PACKSSWB, PACKUSWB, PCMPEQB, PCMPEQD, PCMPGTW, PMADDWD, PMULHW,
                     PUNPCKHBW, PUNPCKHDQ, PUNPCKHWD, PUNPCKLBW, PUNPCKLDQ, PUNPCKLWD, PUNPCKLQDQ, PUNPCKHQDQ,
                     PSLLD, PSLLQ, PSLLW, PSRAD, PSRAW, PSRLD, PSRLQ, PSRLW, PSLLDQ, PSRLDQ,
                     PMULHUW, UNPCKHPS, UNPCKLPS, PINSRW, PSHUFHW, PSHUFLW,
                     SHUFPS, SHUFPD, PSHUFD, MOV, MOVZX, MOVSX, MOVSXD, LEA, XCHG, NOP, NOT, MOVD, MOVQ, PADDB, PADDW,
                     PADDD, PSUBB, PSUBW, PSUBD, PMULLW, PXOR, PAND, POR, MOVSS, MOVAPS, MOVUPS,
                     MOVSD, MOVAPD, MOVUPD, MOVDQA, MOVDQU, ANDPS, ORPS, XORPS, ANDPD, ORPD, XORPD -> {
                    // Explicit operands describe the remaining effects.
                }
            }
        }

        private void branch(final Flag... flags) {
            flow = Flow.BRANCH;
            used.addAll(Set.of(flags));
        }
    }
}

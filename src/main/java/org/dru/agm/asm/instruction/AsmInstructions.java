package org.dru.agm.asm.instruction;

import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmAccess.*;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.instruction.AsmOperandSpec.Kind.*;
import static org.dru.agm.asm.x86.AsmFeature.*;
import static org.dru.agm.asm.x86.AsmMode.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;

/** Canonical operand forms shared by validation and effect analysis. */
public final class AsmInstructions {
    private static final Set<AsmMode> ALL = Set.of(AsmMode.values());
    private static final Set<AsmMode> LONG = Set.of(BITS64);
    private static final Set<AsmMode> LEGACY = Set.of(BITS16, BITS32);
    private static final Map<AsmOpcode, List<AsmForm>> TABLE = build();

    private AsmInstructions() {}

    public static List<AsmForm> forms(final AsmOpcode opcode) {
        return TABLE.get(opcode);
    }

    public static AsmForm resolve(final AsmInstructionNode node, final AsmTarget target) {
        for (final var form : forms(node.opcode()))
            if (form.matches(node, target))
                return form;
        for (final var form : forms(node.opcode())) {
            if (!form.requiredFeatures().isEmpty()
                    && form.matches(node, new AsmTarget(target.mode(), form.requiredFeatures()))) {
                final var missing = EnumSet.copyOf(form.requiredFeatures());
                missing.removeAll(target.features());
                if (!missing.isEmpty())
                    throw new IllegalArgumentException("Invalid " + node.opcode() + ", requires " + missing);
            }
        }
        throw new IllegalArgumentException("Invalid " + node.opcode() + " " + node.operands() + " for " + target);
    }

    private static Map<AsmOpcode, List<AsmForm>> build() {
        final var table = new EnumMap<AsmOpcode, List<AsmForm>>(AsmOpcode.class);
        extended(table);
        bitOperations(table);
        multimedia(table);
        vex(table);
        integers(table);
        control(table);
        floating(table);
        packed(table);
        vectors(table);
        table.replaceAll((op, forms) -> List.copyOf(forms));
        return Map.copyOf(table);
    }

    private record Group(Map<AsmOpcode, List<AsmForm>> table, Set<AsmMode> modes, AsmFeature feature) {
        void add(final AsmOpcode op, final AsmOperandSpec... operands) {
            table.computeIfAbsent(op, key -> new ArrayList<>()).add(new AsmForm(op, modes, feature, List.of(operands)));
        }
    }

    private static AsmOperandSpec reg(final AsmOperandSize size, final AsmAccess access) {
        return new AsmOperandSpec(GPR_REG, size, access);
    }

    private static AsmOperandSpec mem(final AsmOperandSize size, final AsmAccess access) {
        return new AsmOperandSpec(MEM, size, access);
    }

    private static AsmOperandSpec imm(final AsmOperandSize size) {
        return new AsmOperandSpec(IMM, size, READ);
    }

    private static AsmOperandSpec signed32() {
        return new AsmOperandSpec(SIGNED_IMM, DWORD, READ);
    }

    private static AsmOperandSpec spec(final AsmOperandSpec.Kind kind, final AsmAccess access) {
        return new AsmOperandSpec(kind, null, access);
    }

    private static void integers(final Map<AsmOpcode, List<AsmForm>> table) {
        final var base = new Group(table, ALL, null);
        for (final var op : AsmOpcode.values()) {
            final var string = AsmStringOperation.of(op);
            if (string != null) new Group(table, string.bytes() == 8 ? LONG : ALL, null).add(op);
            if (!op.setCondition()) continue;
            base.add(op, reg(BYTE, WRITE));
            base.add(op, mem(BYTE, WRITE));
        }
        for (final var size : List.of(WORD, DWORD, QWORD)) {
            final var conditional = new Group(table, size == QWORD ? LONG : ALL, CMOV);
            for (final var op : AsmOpcode.values()) {
                if (!op.conditionalMove()) continue;
                conditional.add(op, reg(size, READ_WRITE), reg(size, READ));
                conditional.add(op, reg(size, READ_WRITE), mem(size, READ));
            }
        }
        for (final var op : List.of(NOP, CLC, STC, CMC, CLD, STD))
            base.add(op);
        for (final var size : List.of(BYTE, WORD, DWORD, QWORD)) {
            final var g = new Group(table, size == QWORD ? LONG : ALL, null);
            final var r = reg(size, READ);
            final var m = mem(size, READ);
            final var w = reg(size, WRITE);
            final var literal = size == QWORD ? signed32() : imm(size);
            for (final var op : List.of(MOV, ADD, ADC, SUB, SBB, AND, OR, XOR, CMP, TEST, XCHG)) {
                final var access = switch (op) {
                    case MOV -> WRITE;
                    case CMP, TEST -> READ;
                    default -> READ_WRITE;
                };
                final var src = op == XCHG ? READ_WRITE : READ;
                g.add(op, reg(size, access), reg(size, src));
                g.add(op, mem(size, access), reg(size, src));
                if (op != TEST)
                    g.add(op, reg(size, access), mem(size, src));
                if (op != XCHG) {
                    g.add(op, reg(size, access), op == MOV ? imm(size) : literal);
                    g.add(op, mem(size, access), literal);
                    g.add(op, reg(size, access), spec(SYMBOL, READ));
                    g.add(op, mem(size, access), spec(SYMBOL, READ));
                }
            }
            if (size != BYTE) {
                g.add(IMUL, reg(size, READ_WRITE), literal);
                g.add(LEA, w, spec(AsmOperandSpec.Kind.ADDRESS, AsmAccess.ADDRESS));
                for (final var small : List.of(BYTE, WORD, DWORD)) {
                    if (small.bits() >= size.bits())
                        continue;
                    for (final var op : small == DWORD ? List.of(MOVSXD) : List.of(MOVSX, MOVZX)) {
                        g.add(op, w, reg(small, READ));
                        g.add(op, w, mem(small, READ));
                    }
                }
                for (final var source : List.of(r, m)) {
                    g.add(IMUL, reg(size, READ_WRITE), source);
                    g.add(IMUL, w, source, literal);
                }
            }
            for (final var op : List.of(MUL, IMUL, DIV, IDIV)) {
                g.add(op, r);
                g.add(op, m);
            }
            for (final var dst : List.of(reg(size, READ_WRITE), mem(size, READ_WRITE))) {
                for (final var op : List.of(INC, DEC, NEG, NOT))
                    g.add(op, dst);
                if (size != BYTE) {
                    for (final var op : List.of(SHLD, SHRD)) {
                        g.add(op, dst, r, imm(BYTE));
                        g.add(op, dst, r, spec(COUNT, READ));
                    }
                }
                for (final var op : List.of(SHL, SAL, SHR, SAR, ROL, ROR, RCL, RCR)) {
                    g.add(op, dst, imm(BYTE));
                    g.add(op, dst, spec(COUNT, READ));
                }
            }
        }
    }

    private static void control(final Map<AsmOpcode, List<AsmForm>> table) {
        final var g = new Group(table, ALL, null);
        for (final var op : List.of(JMP, CALL, JE, JNE, JZ, JNZ, JA, JAE, JB, JBE, JG, JGE, JL, JLE,
                JO, JNO, JS, JNS, JP, JNP, JC, JNC))
            g.add(op, spec(SYMBOL, READ));
        final var legacy32 = new Group(table, Set.of(BITS32), null);
        legacy32.add(PUSHAD);
        legacy32.add(POPAD);
        g.add(XLATB);
        for (final var op : List.of(LOOP, LOOPE, LOOPNE))
            g.add(op, spec(SYMBOL, READ));
        new Group(table, LEGACY, null).add(PUSH, spec(SYMBOL, READ));
        for (final var size : List.of(WORD, DWORD))
            g.add(BT, mem(size, READ), reg(size, READ));
        g.add(RET);
        g.add(RET, imm(WORD));
        for (final var size : List.of(WORD, DWORD, QWORD)) {
            final var modes = size == QWORD ? LONG : size == DWORD ? LEGACY : ALL;
            final var stack = new Group(table, modes, null);
            stack.add(PUSH, reg(size, READ));
            stack.add(PUSH, mem(size, READ));
            stack.add(POP, reg(size, WRITE));
            stack.add(POP, mem(size, WRITE));
            final var branch = new Group(table, size == QWORD ? LONG : LEGACY, null);
            for (final var op : List.of(CALL, JMP)) {
                branch.add(op, reg(size, READ));
                branch.add(op, mem(size, READ));
            }
        }
        new Group(table, Set.of(BITS16), null).add(PUSH, imm(WORD));
        new Group(table, Set.of(BITS32), null).add(PUSH, imm(DWORD));
        new Group(table, LONG, null).add(PUSH, signed32());
    }

    private static void floating(final Map<AsmOpcode, List<AsmForm>> table) {
        final var g = new Group(table, ALL, X87);
        for (final var op : List.of(FCLEX, FNCLEX, FDECSTP, FDISI, FENI, FINCSTP, FLDL2T, FLDLG2,
                FNDISI, FNENI, FPTAN, FSETPM, FSINCOS, FXAM, FXTRACT, FYL2XP1, FWAIT, FCOMPP, FUCOMPP))
            g.add(op);
        for (final var op : List.of(FFREE, FFREEP)) g.add(op, spec(ST, WRITE));
        for (final var op : List.of(FCOMP, FUCOM, FUCOMP)) g.add(op, spec(ST, READ));
        for (final var size : List.of(DWORD, QWORD)) g.add(FCOMP, mem(size, READ));
        g.add(FBLD, mem(TWORD, READ));
        g.add(FBSTP, mem(TWORD, WRITE));
        g.add(FNSTCW, mem(WORD, WRITE));
        g.add(FNSTSW, spec(ACC16, WRITE));
        for (final var op : List.of(FSTSW, FNSTSW)) g.add(op, mem(WORD, WRITE));
        stateImages(new Group(table, Set.of(BITS16), X87), ENV14, STATE94);
        stateImages(new Group(table, Set.of(BITS32, BITS64), X87), ENV28, STATE108);
        g.add(FNINIT);
        g.add(FINIT);
        for (final var op : List.of(FLD1, FLDZ, FLDPI, FLDL2E, FLDLN2, FABS, FCHS, FSQRT, FSIN, FCOS,
                FRNDINT, F2XM1, FYL2X, FSCALE, FPREM, FPREM1))
            g.add(op);
        final var st = spec(ST, READ);
        final var top = spec(TOP, READ);
        for (final var size : List.of(WORD, DWORD)) {
            g.add(FIST, mem(size, WRITE));
            for (final var op : List.of(FIADD, FISUB, FISUBR, FIMUL, FIDIV, FIDIVR, FICOM, FICOMP))
                g.add(op, mem(size, READ));
        }
        for (final var op : List.of(FCMOVB, FCMOVNB, FCMOVBE, FCMOVE, FCMOVNBE, FCMOVNE, FCMOVNU, FCMOVU))
            g.add(op, spec(TOP, READ_WRITE), st);
        g.add(FLD, st);
        g.add(FXCH, spec(ST, READ_WRITE));
        for (final var op : List.of(FST, FSTP))
            g.add(op, spec(ST, WRITE));
        for (final var size : List.of(DWORD, QWORD, TWORD)) {
            g.add(FLD, mem(size, READ));
            g.add(FSTP, mem(size, WRITE));
            if (size != TWORD)
                g.add(FST, mem(size, WRITE));
        }
        for (final var size : List.of(WORD, DWORD, QWORD)) {
            g.add(FILD, mem(size, READ));
            g.add(FISTP, mem(size, WRITE));
            g.add(FISTTP, mem(size, WRITE));
        }
        for (final var op : List.of(FADD, FSUB, FSUBR, FMUL, FDIV, FDIVR)) {
            g.add(op, mem(DWORD, READ));
            g.add(op, mem(QWORD, READ));
            g.add(op, spec(TOP, READ_WRITE), st);
            g.add(op, spec(ST, READ_WRITE), top);
        }
        for (final var op : List.of(FADDP, FSUBP, FSUBRP, FMULP, FDIVP, FDIVRP))
            g.add(op, spec(ST, READ_WRITE), top);
        for (final var op : List.of(FCOMI, FCOMIP, FUCOMI, FUCOMIP))
            g.add(op, top, st);
    }

    private static void stateImages(final Group g, final AsmOperandSize environment, final AsmOperandSize state) {
        for (final var op : List.of(FSTENV, FNSTENV)) g.add(op, mem(environment, WRITE));
        g.add(FLDENV, mem(environment, READ));
        for (final var op : List.of(FSAVE, FNSAVE)) g.add(op, mem(state, WRITE));
        g.add(FRSTOR, mem(state, READ));
    }

    private static void extended(final Map<AsmOpcode, List<AsmForm>> table) {
        final var base = new Group(table, ALL, null);
        final var legacy = new Group(table, LEGACY, null);
        final var real = new Group(table, Set.of(BITS16), null);
        real.add(PUSHA);
        real.add(POPA);
        real.add(IRET);
        real.add(PUSH, spec(SEG, READ));
        real.add(POP, spec(SEG_DEST, WRITE));
        legacy.add(SALC);
        legacy.add(AAM, imm(BYTE));
        base.add(INT, imm(BYTE));
        for (final var port : List.of(imm(BYTE), spec(PORT, READ))) {
            base.add(IN, spec(ACC8, WRITE), port);
            base.add(OUT, port, spec(ACC8, READ));
        }
        for (final var op : List.of(SAHF, PUSHF, POPF, JMP_SECTION)) base.add(op);
        legacy.add(PUSHFD);
        legacy.add(POPFD);
        new Group(table, LONG, null).add(PUSHFQ);
        new Group(table, LONG, null).add(POPFQ);
        final var fp = new Group(table, ALL, X87);
        fp.add(FNOP);
        fp.add(FTST);
        fp.add(FPATAN);
        fp.add(FSTCW, mem(WORD, WRITE));
        fp.add(FLDCW, mem(WORD, READ));
        fp.add(FSTSW, spec(ACC16, WRITE));
        fp.add(FCOM, spec(ST, READ));
        fp.add(FCOM, mem(DWORD, READ));
        fp.add(FCOM, mem(QWORD, READ));
        final var insert = new Group(table, LONG, SSE41);
        for (final var src : List.of(reg(QWORD, READ), mem(QWORD, READ)))
            insert.add(PINSRQ, spec(VECTOR, READ_WRITE), src, imm(BYTE));
        final var avx = new Group(table, Set.of(BITS32, BITS64), AVX);
        for (final var kind : List.of(VECTOR, WIDE)) {
            final var size = kind == VECTOR ? OWORD : YWORD;
            avx.add(VMOVDQU, spec(kind, WRITE), spec(kind, READ));
            avx.add(VMOVDQU, spec(kind, WRITE), mem(size, READ));
            avx.add(VMOVDQU, mem(size, WRITE), spec(kind, READ));
        }
        for (final var src : List.of(spec(VECTOR, READ), mem(OWORD, READ)))
            new Group(table, avx.modes(), AVX2).add(VINSERTI128, spec(WIDE, WRITE), spec(WIDE, READ), src, imm(BYTE));
    }

    private static void bitOperations(final Map<AsmOpcode, List<AsmForm>> table) {
        new Group(table, ALL, null).add(CPUID);
        new Group(table, ALL, XSAVE).add(XGETBV);
        for (final var size : List.of(WORD, DWORD, QWORD)) {
            final var modes = size == QWORD ? LONG : ALL;
            if (size != WORD) new Group(table, modes, null).add(BSWAP, reg(size, READ_WRITE));
            for (final var src : List.of(reg(size, READ), mem(size, READ))) {
                new Group(table, modes, null).add(BSR, reg(size, WRITE), src);
                new Group(table, modes, BMI1).add(TZCNT, reg(size, WRITE), src);
            }
        }
    }

    private static void multimedia(final Map<AsmOpcode, List<AsmForm>> table) {
        final var amd = new Group(table, ALL, THREEDNOW);
        amd.add(FEMMS);
        amd.add(PREFETCH, mem(BYTE, AsmAccess.ADDRESS));
        final var sse = new Group(table, ALL, SSE);
        final var sse2 = new Group(table, ALL, SSE2);
        sse.add(PREFETCHNTA, mem(BYTE, AsmAccess.ADDRESS));
        sse.add(SFENCE);
        for (final var src : List.of(spec(MM, READ), mem(QWORD, READ))) {
            for (final var op : List.of(PFADD, PFMUL, PFSUB, PFSUBR)) amd.add(op, spec(MM, READ_WRITE), src);
            amd.add(PI2FD, spec(MM, WRITE), src);
            sse.add(CVTPI2PS, spec(VECTOR, READ_WRITE), src);
        }
        sse.add(CVTPS2PI, spec(MM, WRITE), spec(VECTOR, READ));
        sse.add(CVTPS2PI, spec(MM, WRITE), mem(QWORD, READ));
        for (final var op : List.of(MOVHLPS, MOVLHPS)) sse.add(op, spec(VECTOR, READ_WRITE), spec(VECTOR, READ));
        sse.add(MOVLPS, spec(VECTOR, READ_WRITE), mem(QWORD, READ));
        sse.add(MOVLPS, mem(QWORD, WRITE), spec(VECTOR, READ));
        sse.add(PMOVMSKB, reg(DWORD, WRITE), spec(MM, READ));
        sse2.add(PMOVMSKB, reg(DWORD, WRITE), spec(VECTOR, READ));
        sse2.add(MOVNTDQ, mem(OWORD, WRITE), spec(VECTOR, READ));
        sse2.add(PEXTRW, reg(DWORD, WRITE), spec(VECTOR, READ), imm(BYTE));
    }

    private static void vex(final Map<AsmOpcode, List<AsmForm>> table) {
        final var avx = new Group(table, Set.of(BITS32, BITS64), AVX);
        final var avx2 = new Group(table, avx.modes(), AVX2);
        avx.add(VZEROUPPER);
        for (final var size : List.of(DWORD, QWORD)) {
            final var op = size == DWORD ? VMOVD : VMOVQ;
            final var direct = size == DWORD ? avx : new Group(table, LONG, AVX);
            direct.add(op, spec(VECTOR, WRITE), reg(size, READ));
            direct.add(op, reg(size, WRITE), spec(VECTOR, READ));
            avx.add(op, spec(VECTOR, WRITE), mem(size, READ));
            avx.add(op, mem(size, WRITE), spec(VECTOR, READ));
        }
        avx.add(VMOVQ, spec(VECTOR, WRITE), spec(VECTOR, READ));
        for (final var kind : List.of(VECTOR, WIDE)) {
            final var group = kind == VECTOR ? avx : avx2;
            final var size = kind == VECTOR ? OWORD : YWORD;
            final var dst = spec(kind, WRITE);
            final var read = spec(kind, READ);
            avx.add(VMOVDQA, mem(size, WRITE), read);
            avx.add(VMOVNTDQ, mem(size, WRITE), read);
            for (final var src : List.of(read, mem(size, READ))) {
                avx.add(VMOVDQA, dst, src);
                for (final var op : List.of(VPACKSSDW, VPACKSSWB, VPACKUSWB, VPADDB, VPADDD, VPADDW, VPAND,
                        VPCMPEQB, VPCMPEQW, VPMADDWD, VPMULHUW, VPMULHW, VPMULLW, VPOR, VPSIGNW, VPSUBD,
                        VPSUBW, VPUNPCKHBW, VPUNPCKHDQ, VPUNPCKHQDQ, VPUNPCKHWD, VPUNPCKLBW, VPUNPCKLDQ,
                        VPUNPCKLQDQ, VPUNPCKLWD, VPXOR)) group.add(op, dst, read, src);
                group.add(VPABSW, dst, src);
                group.add(VPSHUFD, dst, src, imm(BYTE));
                group.add(VPALIGNR, dst, read, src, imm(BYTE));
                if (kind == WIDE) {
                    group.add(VPERM2I128, dst, read, src, imm(BYTE));
                    group.add(VPERMQ, dst, src, imm(BYTE));
                }
            }
            for (final var op : List.of(VPSLLDQ, VPSLLW, VPSRAD, VPSRAW, VPSRLD, VPSRLDQ, VPSRLW))
                group.add(op, dst, read, imm(BYTE));
        }
        for (final var dst : List.of(spec(VECTOR, WRITE), mem(OWORD, WRITE)))
            avx2.add(VEXTRACTI128, dst, spec(WIDE, READ), imm(BYTE));
        for (final var src : List.of(spec(VECTOR, READ), mem(OWORD, READ)))
            avx2.add(VPMOVZXBW, spec(WIDE, WRITE), src);
    }

    private static void packed(final Map<AsmOpcode, List<AsmForm>> table) {
        new Group(table, ALL, MMX).add(EMMS);
        for (final var kind : List.of(MM, VECTOR)) {
            final var g = new Group(table, ALL, kind == MM ? MMX : SSE2);
            final var size = kind == MM ? QWORD : OWORD;
            for (final var op : List.of(PSLLD, PSLLQ, PSLLW, PSRAD, PSRAW, PSRLD, PSRLQ, PSRLW)) {
                g.add(op, spec(kind, READ_WRITE), imm(BYTE));
                g.add(op, spec(kind, READ_WRITE), spec(kind, READ));
                g.add(op, spec(kind, READ_WRITE), mem(size, READ));
            }
            for (final var op : List.of(PUNPCKLBW, PUNPCKLDQ, PUNPCKLWD)) {
                g.add(op, spec(kind, READ_WRITE), spec(kind, READ));
                g.add(op, spec(kind, READ_WRITE), mem(kind == MM ? DWORD : OWORD, READ));
            }
            if (kind == VECTOR) {
                for (final var op : List.of(PSLLDQ, PSRLDQ)) g.add(op, spec(VECTOR, READ_WRITE), imm(BYTE));
                for (final var src : List.of(spec(VECTOR, READ), mem(OWORD, READ))) {
                    for (final var op : List.of(PUNPCKLQDQ, PUNPCKHQDQ, PMULHUW))
                        g.add(op, spec(VECTOR, READ_WRITE), src);
                    for (final var op : List.of(UNPCKHPS, UNPCKLPS))
                        new Group(table, ALL, SSE).add(op, spec(VECTOR, READ_WRITE), src);
                    for (final var op : List.of(PSHUFHW, PSHUFLW)) g.add(op, spec(VECTOR, WRITE), src, imm(BYTE));
                    for (final var op : List.of(CVTDQ2PS, CVTPS2DQ)) g.add(op, spec(VECTOR, WRITE), src);
                }
                for (final var src : List.of(reg(DWORD, READ), mem(WORD, READ)))
                    g.add(PINSRW, spec(VECTOR, READ_WRITE), src, imm(BYTE));
            }
            for (final var op : List.of(PACKSSDW, PACKSSWB, PACKUSWB, PCMPEQB, PCMPEQD, PCMPGTW,
                    PMADDWD, PMULHW, PUNPCKHBW, PUNPCKHDQ, PUNPCKHWD, PCMPEQW, PADDB, PADDW, PADDD, PSUBB, PSUBW, PSUBD, PMULLW, PXOR, PAND, POR)) {
                g.add(op, spec(kind, READ_WRITE), spec(kind, READ));
                g.add(op, spec(kind, READ_WRITE), mem(size, READ));
            }
            for (final var width : List.of(DWORD, QWORD)) {
                final var op = width == QWORD ? MOVQ : MOVD;
                final var direct = new Group(table, width == QWORD ? LONG : ALL, g.feature());
                direct.add(op, spec(kind, WRITE), reg(width, READ));
                direct.add(op, reg(width, WRITE), spec(kind, READ));
                g.add(op, spec(kind, WRITE), mem(width, READ));
                g.add(op, mem(width, WRITE), spec(kind, READ));
            }
            g.add(MOVQ, spec(kind, WRITE), spec(kind, READ));
        }
    }

    private static void vectors(final Map<AsmOpcode, List<AsmForm>> table) {
        for (final var feature : List.of(SSE, SSE2)) {
            final var g = new Group(table, ALL, feature);
            final boolean single = feature == SSE;
            final var scalar = single ? DWORD : QWORD;
            final var read = spec(VECTOR, READ);
            final var write = spec(VECTOR, WRITE);
            final var update = spec(VECTOR, READ_WRITE);
            if (single) {
                g.add(CVTSI2SS, update, reg(DWORD, READ));
                g.add(CVTSI2SS, update, mem(DWORD, READ));
                final var wide = new Group(table, LONG, SSE);
                wide.add(CVTSI2SS, update, reg(QWORD, READ));
                wide.add(CVTSI2SS, update, mem(QWORD, READ));
            }
            for (final var source : List.of(read, mem(OWORD, READ))) {
                g.add(single ? SHUFPS : SHUFPD, update, source, imm(BYTE));
                if (!single)
                    g.add(PSHUFD, write, source, imm(BYTE));
            }
            final var moves = single ? List.of(MOVSS, MOVAPS, MOVUPS)
                    : List.of(MOVSD, MOVAPD, MOVUPD, MOVDQA, MOVDQU);
            for (final var op : moves) {
                final boolean partial = op == MOVSS || op == MOVSD;
                final var size = partial ? scalar : OWORD;
                g.add(op, partial ? update : write, read);
                g.add(op, write, mem(size, READ));
                g.add(op, mem(size, WRITE), read);
            }
            for (final var op : single ? List.of(COMISS, UCOMISS) : List.of(COMISD, UCOMISD)) {
                g.add(op, read, read);
                g.add(op, read, mem(scalar, READ));
            }
            for (final var op : single ? List.of(ADDSS, SUBSS, MULSS, DIVSS, MINSS, MAXSS, SQRTSS)
                    : List.of(ADDSD, SUBSD, MULSD, DIVSD, MINSD, MAXSD, SQRTSD)) {
                g.add(op, update, read);
                g.add(op, update, mem(scalar, READ));
            }
            for (final var op : single ? List.of(ADDPS, SUBPS, MULPS, DIVPS, MINPS, MAXPS, SQRTPS, ANDPS, ORPS, XORPS)
                    : List.of(ADDPD, SUBPD, MULPD, DIVPD, MINPD, MAXPD, SQRTPD, ANDPD, ORPD, XORPD)) {
                final var dst = op == SQRTPS || op == SQRTPD ? write : update;
                g.add(op, dst, read);
                g.add(op, dst, mem(OWORD, READ));
            }
        }
    }
}

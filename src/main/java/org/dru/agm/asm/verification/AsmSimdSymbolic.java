package org.dru.agm.asm.verification;

import com.microsoft.z3.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmSymbolic.Result.*;
import static org.dru.agm.asm.x86.AsmRegisterFamily.*;

/** Exact bit-vector proofs for register-only SIMD operations. */
public final class AsmSimdSymbolic {
    private final Context ctx;
    private final BitVecExpr[] xmm = new BitVecExpr[16];
    private final BitVecExpr[] gpr = new BitVecExpr[16];

    private AsmSimdSymbolic(final Context ctx, final AsmMode mode) {
        this.ctx = ctx;
        for (int i = 0; i < 16; i++) {
            xmm[i] = ctx.mkBVConst("xmm" + i, 128);
            gpr[i] = ctx.mkBVConst("gpr" + i, mode == AsmMode.BITS64 ? 64 : 32);
        }
    }

    private BitVecExpr element(final BitVecExpr value, final int index, final int width) {
        return ctx.mkExtract((index + 1) * width - 1, index * width, value);
    }

    private BitVecExpr packed(final AsmOpcode op, final BitVecExpr a, final BitVecExpr b, final int control) {
        final int width = switch (op) {
            case PADDB, PSUBB -> 8;
            case PADDW, PSUBW, PMULLW -> 16;
            case SHUFPD -> 64;
            default -> 32;
        };
        BitVecExpr result = null;
        for (int i = 128 / width - 1; i >= 0; i--) {
            final var x = element(a, i, width);
            final var y = element(b, i, width);
            final var lane = switch (op) {
                case PADDB, PADDW, PADDD -> ctx.mkBVAdd(x, y);
                case PSUBB, PSUBW, PSUBD -> ctx.mkBVSub(x, y);
                case PMULLW -> ctx.mkBVMul(x, y);
                case PSHUFD -> element(b, control >>> (2 * i) & 3, 32);
                case SHUFPS -> element(i < 2 ? a : b, control >>> (2 * i) & 3, 32);
                case SHUFPD -> element(i == 0 ? a : b, control >>> i & 1, 64);
                default -> throw new AssertionError(op);
            };
            result = result == null ? lane : ctx.mkConcat(result, lane);
        }
        return result;
    }

    private boolean execute(final AsmProgramNode p) {
        if (p.sections().size() != 1)
            return false;
        for (final var node : p.sections().getFirst().children()) {
            if (!(node instanceof AsmInstructionNode n))
                return false;
            AsmInstructions.resolve(n, p.target());
            final var args = n.operands();
            if (n.opcode() == NOP)
                continue;
            if (args.size() < 2 || !(args.getFirst() instanceof AsmRegister dst)
                    || !(args.get(1) instanceof AsmRegister src))
                return false;
            final var op = n.opcode();
            if (op == MOVD || op == MOVQ) {
                if (dst.family() != XMM && src.family() != XMM)
                    return false;
                final int width = op == MOVD ? 32 : 64;
                final var source = src.family() == XMM ? xmm[src.index()] : gpr[src.index()];
                final var bank = dst.family() == XMM ? xmm : gpr;
                bank[dst.index()] = ctx.mkZeroExt(bank[dst.index()].getSortSize() - width, element(source, 0, width));
                continue;
            }
            if (dst.family() != XMM || src.family() != XMM)
                return false;
            final var a = xmm[dst.index()];
            final var b = xmm[src.index()];
            final int control = args.getLast() instanceof AsmImmediate k ? (int) k.value() : 0;
            final var value = switch (op) {
                case MOVAPS, MOVUPS, MOVAPD, MOVUPD, MOVDQA, MOVDQU -> b;
                case MOVSS -> ctx.mkConcat(ctx.mkExtract(127, 32, a), element(b, 0, 32));
                case MOVSD -> ctx.mkConcat(element(a, 1, 64), element(b, 0, 64));
                case PAND, ANDPS, ANDPD -> ctx.mkBVAND(a, b);
                case POR, ORPS, ORPD -> ctx.mkBVOR(a, b);
                case PXOR, XORPS, XORPD -> ctx.mkBVXOR(a, b);
                case PADDB, PADDW, PADDD, PSUBB, PSUBW, PSUBD, PMULLW, SHUFPS, SHUFPD, PSHUFD ->
                        packed(op, a, b, control);
                default -> null;
            };
            if (value == null)
                return false;
            xmm[dst.index()] = value;
        }
        return true;
    }

    public static AsmSymbolic.Result verify(final AsmProgramNode original, final AsmProgramNode candidate) {
        if (!original.target().equals(candidate.target()))
            throw new IllegalArgumentException("Targets differ");
        try (final var ctx = new Context()) {
            final var a = new AsmSimdSymbolic(ctx, original.target().mode());
            final var b = new AsmSimdSymbolic(ctx, candidate.target().mode());
            if (!a.execute(original) || !b.execute(candidate))
                return INCONCLUSIVE;
            final var differences = new ArrayList<BoolExpr>();
            for (int i = 0; i < 16; i++) {
                differences.add(ctx.mkNot(ctx.mkEq(a.xmm[i], b.xmm[i])));
                differences.add(ctx.mkNot(ctx.mkEq(a.gpr[i], b.gpr[i])));
            }
            final var solver = ctx.mkSolver();
            final var options = ctx.mkParams();
            options.add("timeout", 3000);
            solver.setParameters(options);
            return switch (solver.check(ctx.mkOr(differences.toArray(BoolExpr[]::new)))) {
                case SATISFIABLE -> DIFFERENT;
                case UNSATISFIABLE -> EQUIVALENT;
                case UNKNOWN -> INCONCLUSIVE;
            };
        }
    }
}

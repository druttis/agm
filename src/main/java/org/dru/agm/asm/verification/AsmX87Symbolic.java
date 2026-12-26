package org.dru.agm.asm.verification;

import com.microsoft.z3.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmSymbolic.Result.*;

/** Bit-exact register transformations on a contiguous stack, with masked exceptions. */
public final class AsmX87Symbolic {
    public enum Observation { STATUS, IGNORE_STATUS }
    private record Store(AsmMemory address, BitVecExpr source) {}

    private final Context ctx;
    private final List<BitVecExpr> stack = new ArrayList<>();
    private final List<Store> stores = new ArrayList<>();
    private BoolExpr c1;
    private BitVecExpr comparison;
    private BoolExpr invalid;
    private BoolExpr denormal;

    private AsmX87Symbolic(final Context ctx, final int depth) {
        this.ctx = ctx;
        comparison = ctx.mkBVConst("initialC320", 3);
        invalid = ctx.mkBoolConst("initialIE");
        denormal = ctx.mkBoolConst("initialDE");
        c1 = ctx.mkBoolConst("initialC1");
        for (int i = 0; i < depth; i++)
            stack.add(ctx.mkBVConst("st" + i, 80));
    }

    private void testZero(final BitVecExpr value) {
        final var exponent = ctx.mkExtract(78, 64, value);
        final var significand = ctx.mkExtract(63, 0, value);
        final var tiny = ctx.mkEq(exponent, ctx.mkBV(0, 15));
        final var zero = ctx.mkAnd(tiny, ctx.mkEq(significand, ctx.mkBV(0, 64)));
        final var unsupported = ctx.mkAnd(ctx.mkNot(tiny), ctx.mkEq(ctx.mkExtract(63, 63, value), ctx.mkBV(0, 1)));
        final var nan = ctx.mkAnd(ctx.mkEq(exponent, ctx.mkBV(32767, 15)),
                ctx.mkNot(ctx.mkEq(significand, ctx.mkBV(Long.MIN_VALUE, 64))));
        final var unordered = ctx.mkOr(unsupported, nan);
        invalid = ctx.mkOr(invalid, unordered);
        denormal = ctx.mkOr(denormal, ctx.mkAnd(tiny, ctx.mkNot(zero)));
        final var sign = ctx.mkZeroExt(2, ctx.mkExtract(79, 79, value));
        comparison = (BitVecExpr) ctx.mkITE(unordered, ctx.mkBV(7, 3), ctx.mkITE(zero, ctx.mkBV(4, 3), sign));
    }

    private boolean execute(final AsmProgramNode program, final Observation observation) {
        if (program.sections().size() != 1)
            return false;
        for (final var node : program.sections().getFirst().children()) {
            if (!(node instanceof AsmInstructionNode n))
                return false;
            AsmInstructions.resolve(n, program.target());
            final var arg = n.operands().isEmpty() ? null : n.operands().getFirst();
            final int i = arg instanceof AsmRegister r ? r.index() : 0;
            c1 = ctx.mkFalse();
            switch (n.opcode()) {
                case FTST -> {
                    if (stack.isEmpty()) return false;
                    testZero(stack.getFirst());
                }
                case FLD1, FLDZ -> {
                    if (stack.size() == 8)
                        return false;
                    final var value = n.opcode() == FLD1 ? AsmFloat80.ONE : AsmFloat80.ZERO;
                    stack.addFirst(ctx.mkConcat(ctx.mkBV(value.signExponent(), 16),
                            ctx.mkBV(value.significand(), 64)));
                }
                case FLD -> {
                    if (!(arg instanceof AsmRegister) || i >= stack.size() || stack.size() == 8)
                        return false;
                    stack.addFirst(stack.get(i));
                }
                case FXCH -> {
                    if (i >= stack.size())
                        return false;
                    Collections.swap(stack, 0, i);
                }
                case FST, FSTP -> {
                    if (i >= stack.size())
                        return false;
                    if (arg instanceof AsmMemory m) {
                        if (observation == Observation.STATUS || m.symbol() != null || m.base() == AsmRegister.RIP)
                            return false;
                        stores.add(new Store(m, stack.getFirst()));
                    } else {
                        stack.set(i, stack.getFirst());
                    }
                    if (n.opcode() == FSTP)
                        stack.removeFirst();
                }
                case FABS, FCHS -> {
                    if (stack.isEmpty())
                        return false;
                    final var x = stack.getFirst();
                    final var sign = n.opcode() == FABS ? ctx.mkBV(0, 1) : ctx.mkBVNot(ctx.mkExtract(79, 79, x));
                    stack.set(0, ctx.mkConcat(sign, ctx.mkExtract(78, 0, x)));
                }
                default -> { return false; }
            }
        }
        return true;
    }

    public static AsmSymbolic.Result verify(final AsmProgramNode original, final AsmProgramNode candidate,
                                             final int depth, final Observation observation) {
        Objects.requireNonNull(observation);
        if (depth < 0 || depth > 8 || !original.target().equals(candidate.target()))
            throw new IllegalArgumentException("Invalid depth or target");
        try (final var ctx = new Context()) {
            final var a = new AsmX87Symbolic(ctx, depth);
            final var b = new AsmX87Symbolic(ctx, depth);
            if (!a.execute(original, observation) || !b.execute(candidate, observation)
                    || a.stores.size() != b.stores.size())
                return INCONCLUSIVE;
            final var solver = ctx.mkSolver();
            final var options = ctx.mkParams();
            options.add("timeout", 3000);
            solver.setParameters(options);
            // Equal store traces suffice for every rounding mode. Unequal sources may round alike.
            for (int i = 0; i < a.stores.size(); i++) {
                final var x = a.stores.get(i);
                final var y = b.stores.get(i);
                if (!x.address.equals(y.address)
                        || solver.check(ctx.mkNot(ctx.mkEq(x.source, y.source))) != Status.UNSATISFIABLE)
                    return INCONCLUSIVE;
            }
            if (a.stack.size() != b.stack.size())
                return DIFFERENT;
            final var equal = new ArrayList<BoolExpr>();
            if (observation == Observation.STATUS) {
                equal.add(ctx.mkEq(a.c1, b.c1));
                equal.add(ctx.mkEq(a.comparison, b.comparison));
                equal.add(ctx.mkEq(a.invalid, b.invalid));
                equal.add(ctx.mkEq(a.denormal, b.denormal));
            }
            for (int i = 0; i < a.stack.size(); i++)
                equal.add(ctx.mkEq(a.stack.get(i), b.stack.get(i)));
            return switch (solver.check(ctx.mkNot(ctx.mkAnd(equal.toArray(BoolExpr[]::new))))) {
                case SATISFIABLE -> DIFFERENT;
                case UNSATISFIABLE -> EQUIVALENT;
                case UNKNOWN -> INCONCLUSIVE;
            };
        }
    }
}

package org.dru.agm.asm.verification;

import com.microsoft.z3.*;
import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmEffects.Flag.*;
import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Quantifier-free array and bit-vector semantics. Only UNSAT proves equivalence. */
public final class AsmSymbolic {
    private final Context ctx;
    private final BitVecExpr[] regs = new BitVecExpr[16];
    private final Map<Flag, BoolExpr> flags = new EnumMap<>(Flag.class);

    private ArrayExpr<BitVecSort, BitVecSort> memory;
    private final BitVecExpr initialSp;
    private final int privateBytes;
    private BoolExpr active;
    private final List<Exit> exits = new ArrayList<>();

    private record Exit(BoolExpr guard, BitVecExpr[] registers, Map<Flag, BoolExpr> flags,
                        ArrayExpr<BitVecSort, BitVecSort> memory, BitVecExpr fault, boolean write) {}

    private AsmSymbolic(final Context ctx, final AsmSequence sequence, final int privateBytes) {
        this.ctx = ctx;
        this.privateBytes = privateBytes;
        memory = ctx.mkArrayConst("memory", ctx.mkBitVecSort(64), ctx.mkBitVecSort(8));
        active = ctx.mkTrue();
        final int width = sequence.target().mode() == AsmMode.BITS64 ? 64 : 32;
        for (int i = 0; i < regs.length; i++)
            regs[i] = ctx.mkBVConst("r" + i, width);
        for (final var flag : Flag.values())
            flags.put(flag, ctx.mkBoolConst(flag.name()));
        initialSp = resize(read(sequence.stackPointer()), 64);
        execute(sequence);
        snapshot(active, null, false);
    }

    private void snapshot(final BoolExpr guard, final BitVecExpr fault, final boolean write) {
        exits.add(new Exit(guard, regs.clone(), Map.copyOf(flags), memory, fault, write));
    }

    private BitVecExpr resize(final BitVecExpr value, final int width) {
        return width < value.getSortSize() ? ctx.mkExtract(width - 1, 0, value)
                : ctx.mkZeroExt(width - value.getSortSize(), value);
    }

    private BitVecExpr address(final AsmMemory m, final AsmMode mode) {
        final int width = m.addressSizeIn(mode).bits();
        BitVecExpr addr = ctx.mkBV(m.displacement(), width);
        if (m.base() != null)
            addr = ctx.mkBVAdd(addr, read(m.base()));
        if (m.index() != null)
            addr = ctx.mkBVAdd(addr, ctx.mkBVMul(read(m.index()), ctx.mkBV(m.scale(), width)));
        return resize(addr, 64);
    }

    private BoolExpr hidden(final BitVecExpr addr) {
        if (privateBytes == 0)
            return ctx.mkFalse();
        final var size = ctx.mkBV(privateBytes, 64);
        return ctx.mkBVULT(ctx.mkBVSub(addr, ctx.mkBVSub(initialSp, size)), size);
    }

    private BitVecExpr offset(final BitVecExpr base, final int i) {
        return ctx.mkBVAdd(base, ctx.mkBV(i, 64));
    }

    private void check(final BitVecExpr addr, final int bytes, final boolean write) {
        final var permission = ctx.mkArrayConst(write ? "writable" : "readable",
                ctx.mkBitVecSort(64), ctx.getBoolSort());
        var allowed = ctx.mkTrue();
        var first = addr;
        for (int i = bytes - 1; i >= 0; i--) {
            final var p = offset(addr, i);
            final var ok = ctx.mkOr(hidden(p), ctx.mkSelect(permission, p));
            first = (BitVecExpr) ctx.mkITE(ok, first, p);
            allowed = ctx.mkAnd(allowed, ok);
        }
        snapshot(ctx.mkAnd(active, ctx.mkNot(allowed)), first, write);
        active = ctx.mkAnd(active, allowed);
    }

    private BitVecExpr load(final BitVecExpr addr, final int bytes) {
        check(addr, bytes, false);
        var result = (BitVecExpr) ctx.mkSelect(memory, addr);
        for (int i = 1; i < bytes; i++)
            result = ctx.mkConcat(ctx.mkSelect(memory, offset(addr, i)), result);
        return result;
    }

    private void store(final BitVecExpr addr, final int bytes, final BitVecExpr value) {
        check(addr, bytes, true);
        for (int i = 0; i < bytes; i++)
            memory = ctx.mkStore(memory, offset(addr, i), ctx.mkExtract(i * 8 + 7, i * 8, value));
    }

    private void transfer(final AsmSequence sequence, final AsmInstructionNode node) {
        final var mode = sequence.target().mode();
        final var op = node.opcode();
        final var src = node.operands().getLast();
        final var dst = node.operands().getFirst();
        final var sp = sequence.stackPointer();
        final int bytes = sequence.stackBytes(dst);
        final int width = sp.size().bits();
        if (op == POP) {
            final var value = load(resize(read(sp), 64), bytes);
            final var old = regs[sp.index()];
            final var next = ctx.mkBVAdd(read(sp), ctx.mkBV(bytes, width));
            write(sp, next);
            if (dst instanceof AsmMemory m) {
                final var addr = address(m, mode);
                regs[sp.index()] = old; // A fault observes the pre-instruction state.
                store(addr, bytes, value);
                write(sp, next);
            } else {
                write((AsmRegister) dst, value);
            }
            return;
        }
        final var value = switch (src) {
            case AsmMemory m -> op == LEA ? resize(address(m, mode), bytes * 8)
                    : load(address(m, mode), m.size().bytes());
            case AsmRegister r -> read(r);
            case AsmImmediate k -> ctx.mkBV(k.value(), bytes * 8);
            default -> throw new IllegalArgumentException("Invalid source");
        };
        if (op == PUSH) {
            final var next = ctx.mkBVSub(read(sp), ctx.mkBV(bytes, width));
            store(resize(next, 64), bytes, value);
            write(sp, next);
        } else if (dst instanceof AsmMemory m) {
            store(address(m, mode), bytes, value);
        } else {
            write((AsmRegister) dst, value);
        }
    }

    private BitVecExpr read(final AsmRegister r) {
        return ctx.mkExtract(r.bitOffset() + r.size().bits() - 1, r.bitOffset(), regs[r.index()]);
    }

    private BoolExpr bit(final BitVecExpr x, final int i) {
        return ctx.mkEq(ctx.mkExtract(i, i, x), ctx.mkBV(1, 1));
    }

    private void write(final AsmRegister r, final BitVecExpr value) {
        final var old = regs[r.index()];
        final int width = old.getSortSize();
        final int high = r.bitOffset() + r.size().bits();
        var result = value;
        if (r.bitOffset() > 0)
            result = ctx.mkConcat(result, ctx.mkExtract(r.bitOffset() - 1, 0, old));
        if (high < width)
            result = high == 32 ? ctx.mkZeroExt(width - high, result)
                    : ctx.mkConcat(ctx.mkExtract(width - 1, high, old), result);
        regs[r.index()] = result;
    }

    private void execute(final AsmSequence sequence) {
        for (final var node : sequence.code()) {
            final var op = node.opcode();
            if (op == NOP)
                continue;
            if (op == MOV || op == LEA || op == PUSH || op == POP) {
                transfer(sequence, node);
                continue;
            }
            final var dst = (AsmRegister) node.operands().getFirst();
            final int width = dst.size().bits();
            final var zero = ctx.mkBV(0, width);
            final var left = op == NEG ? zero : read(dst);
            final var arg = node.operands().getLast();
            final var right = op == INC || op == DEC ? ctx.mkBV(1, width)
                    : arg instanceof AsmRegister r ? read(r) : ctx.mkBV(((AsmImmediate) arg).value(), width);
            final var value = switch (op) {
                case NOT -> ctx.mkBVNot(left);
                case ADD, INC -> ctx.mkBVAdd(left, right);
                case SUB, DEC, NEG, CMP -> ctx.mkBVSub(left, right);
                case AND, TEST -> ctx.mkBVAND(left, right);
                case OR -> ctx.mkBVOR(left, right);
                case XOR -> ctx.mkBVXOR(left, right);
                default -> throw new AssertionError(op);
            };
            if (op != CMP && op != TEST)
                write(dst, value);
            if (op == NOT)
                continue;
            flags.put(ZF, ctx.mkEq(zero, value));
            flags.put(SF, bit(value, width - 1));
            var parity = ctx.mkTrue();
            for (int i = 0; i < 8; i++)
                parity = ctx.mkXor(parity, bit(value, i));
            flags.put(PF, parity);
            if (op == XOR || op == OR || op == TEST || op == AND) {
                flags.remove(AF);
                flags.put(CF, ctx.mkFalse());
                flags.put(OF, ctx.mkFalse());
            } else {
                final boolean plus = op == ADD || op == INC;
                final var a = ctx.mkZeroExt(1, left);
                final var b = ctx.mkZeroExt(1, right);
                if (op != INC && op != DEC)
                    flags.put(CF, bit(plus ? ctx.mkBVAdd(a, b) : ctx.mkBVSub(a, b), width));
                final var lo = ctx.mkExtract(3, 0, left);
                final var ro = ctx.mkExtract(3, 0, right);
                flags.put(AF, plus ? ctx.mkBVULT(ctx.mkExtract(3, 0, value), lo) : ctx.mkBVULT(lo, ro));
                final var sa = ctx.mkSignExt(1, left);
                final var sb = ctx.mkSignExt(1, right);
                final var exact = plus ? ctx.mkBVAdd(sa, sb) : ctx.mkBVSub(sa, sb);
                flags.put(OF, ctx.mkNot(ctx.mkEq(exact, ctx.mkSignExt(1, value))));
            }
        }
    }

    public static boolean equivalent(final AsmSequence original, final AsmSequence candidate) {
        return equivalent(original, candidate, 0);
    }

    private BoolExpr same(final Exit x, final Exit y, final BitVecExpr witness) {
        if ((x.fault == null) != (y.fault == null) || x.write != y.write || !x.flags.keySet().equals(y.flags.keySet()))
            return ctx.mkFalse();
        final var equal = new ArrayList<BoolExpr>();
        if (x.fault != null)
            equal.add(ctx.mkEq(x.fault, y.fault));
        for (int i = 0; i < regs.length; i++)
            equal.add(ctx.mkEq(x.registers[i], y.registers[i]));
        x.flags.forEach((f, v) -> equal.add(ctx.mkEq(v, y.flags.get(f))));
        equal.add(ctx.mkOr(hidden(witness),
                ctx.mkEq(ctx.mkSelect(x.memory, witness), ctx.mkSelect(y.memory, witness))));
        return ctx.mkAnd(equal.toArray(BoolExpr[]::new));
    }

    public static boolean equivalent(final AsmSequence original, final AsmSequence candidate, final int privateBytes) {
        if (privateBytes < 0 || privateBytes > 65535)
            throw new IllegalArgumentException("Invalid private stack size");
        if (!original.target().equals(candidate.target()))
            throw new IllegalArgumentException("Targets differ");
        try (final var ctx = new Context()) {
            final var a = new AsmSymbolic(ctx, original, privateBytes);
            final var b = new AsmSymbolic(ctx, candidate, privateBytes);
            final var witness = ctx.mkBVConst("observedByte", 64);
            final var same = new ArrayList<BoolExpr>();
            for (final var x : a.exits)
                for (final var y : b.exits)
                    same.add(ctx.mkImplies(ctx.mkAnd(x.guard, y.guard), a.same(x, y, witness)));
            final var solver = ctx.mkSolver();
            final var options = ctx.mkParams();
            options.add("timeout", 3000);
            solver.setParameters(options);
            solver.add(new BoolExpr[]{ctx.mkBVUGE(a.initialSp, ctx.mkBV(privateBytes, 64)),
                    ctx.mkNot(ctx.mkAnd(same.toArray(BoolExpr[]::new)))});
            return solver.check() == Status.UNSATISFIABLE;
        }
    }
}

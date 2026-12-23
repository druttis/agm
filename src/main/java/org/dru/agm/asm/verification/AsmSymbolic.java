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
    static final int TIMEOUT_MS = 3000;
    private final Context ctx;
    private final List<BitVecExpr> accessed = new ArrayList<>();
    private final BitVecExpr[] regs = new BitVecExpr[16];
    private final Map<Flag, BoolExpr> flags = new EnumMap<>(Flag.class);

    private ArrayExpr<BitVecSort, BitVecSort> memory;
    private final BitVecExpr initialSp;
    private final int privateBytes;
    private BoolExpr active;
    private final List<Exit> exits = new ArrayList<>();

    private record Exit(BoolExpr guard, BitVecExpr[] registers, Map<Flag, BoolExpr> flags,
                        ArrayExpr<BitVecSort, BitVecSort> memory, BitVecExpr fault, boolean write, String name) {}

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
        exits.add(new Exit(guard, regs.clone(), Map.copyOf(flags), memory, fault, write, fault == null ? "#end" : "#fault"));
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
            accessed.add(p);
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
            if (op == CLD || op == STD) {
                flags.put(DF, ctx.mkBool(op == STD));
                continue;
            }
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
            if (op == IMUL) {
                final var src = read((AsmRegister) node.operands().get(1));
                final var product = ctx.mkBVMul(ctx.mkSignExt(width, src), ctx.mkSignExt(width, right));
                final var low = ctx.mkExtract(width - 1, 0, product);
                final var overflow = ctx.mkNot(ctx.mkEq(product, ctx.mkSignExt(width, low)));
                write(dst, low);
                flags.keySet().removeAll(List.of(AF, SF, PF, ZF));
                flags.put(CF, overflow);
                flags.put(OF, overflow);
                continue;
            }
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
        if (!x.name.equals(y.name) || (x.fault == null) != (y.fault == null) || x.write != y.write || !x.flags.keySet().equals(y.flags.keySet()))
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
            return a.compare(b) == Result.EQUIVALENT;
        }
    }

    public enum Result { EQUIVALENT, DIFFERENT, INCONCLUSIVE }

    public static Result verify(final AsmFlow original, final AsmFlow candidate, final AsmFlow.Limits limits) {
        if (!original.entry().target().equals(candidate.entry().target()))
            throw new IllegalArgumentException("Targets differ");
        return check(original, candidate, limits).result();
    }

    static Result verifyRegisters(final AsmSequence original, final AsmSequence candidate, final AsmAbi abi) {
        try (final var ctx = new Context()) {
            final var input = new AsmSymbolic(ctx, new AsmSequence(original.target(), List.of()), 0);
            final var a = new AsmSymbolic(ctx, original, 0);
            final var b = new AsmSymbolic(ctx, candidate, 0);
            final var checks = new ArrayList<BoolExpr>();
            checks.add(ctx.mkEq(a.read(abi.result()), b.read(abi.result())));
            for (final var reg : abi.preserved()) {
                checks.add(ctx.mkEq(a.read(reg), input.read(reg)));
                checks.add(ctx.mkEq(b.read(reg), input.read(reg)));
            }
            final var solver = a.solver();
            return result(solver.check(ctx.mkNot(ctx.mkAnd(checks.toArray(BoolExpr[]::new)))));
        }
    }

    private Solver solver() {
        final var solver = ctx.mkSolver();
        final var options = ctx.mkParams();
        options.add("timeout", TIMEOUT_MS);
        solver.setParameters(options);
        return solver;
    }

    private record Path(int pc, int steps, Exit state) {}

    private Exit state(final BoolExpr guard, final String name) {
        return new Exit(guard, regs.clone(), Map.copyOf(flags), memory, null, false, name);
    }

    private Optional<String> explore(final AsmFlow flow, final AsmFlow.Limits limits) {
        final var pending = new ArrayDeque<Path>();
        pending.push(new Path(0, 0, exits.removeFirst()));
        final var solver = solver();
        while (!pending.isEmpty()) {
            final var path = pending.pop();
            final var saved = path.state;
            System.arraycopy(saved.registers, 0, regs, 0, regs.length);
            flags.clear();
            flags.putAll(saved.flags);
            memory = saved.memory;
            active = saved.guard;
            int pc = path.pc;
            for (int steps = path.steps; ; steps++) {
                final var exit = flow.exit(pc);
                if (exit != null) {
                    exits.add(state(active, exit));
                    break;
                }
                if (steps == limits.steps())
                    return Optional.of("Step limit reached");
                final var step = flow.step(pc++);
                if (step.opcode() == RET) {
                    exits.add(state(active, "#ret"));
                    break;
                }
                if (step.operation() != null) {
                    final int before = exits.size();
                    execute(step.operation());
                    if (exits.size() == before)
                        continue;
                    // Memory checks also fork into faults and successful execution.
                    for (int i = exits.size() - 1; i >= before; i--) {
                        final var status = solver.check(exits.get(i).guard);
                        if (status == Status.UNKNOWN)
                            return Optional.of(solver.getReasonUnknown());
                        if (status == Status.UNSATISFIABLE)
                            exits.remove(i);
                    }
                    final var status = solver.check(active);
                    if (status == Status.UNKNOWN)
                        return Optional.of(solver.getReasonUnknown());
                    if (status == Status.UNSATISFIABLE)
                        break;
                } else if (step.opcode() == JMP) {
                    pc = step.destination();
                } else {
                    if (!flags.keySet().containsAll(step.reads()))
                        return Optional.of("Undefined branch condition");
                    final var condition = AsmFlow.condition(step.opcode(), flags, ctx::mkNot, ctx::mkOr, ctx::mkXor);
                    for (final boolean taken : List.of(true, false)) {
                        final var guard = (BoolExpr) ctx.mkAnd(active, taken ? condition : ctx.mkNot(condition)).simplify();
                        final var status = solver.check(guard);
                        if (status == Status.UNKNOWN)
                            return Optional.of(solver.getReasonUnknown());
                        if (status == Status.SATISFIABLE)
                            pending.push(new Path(taken ? step.destination() : pc, steps + 1, state(guard, null)));
                    }
                    break;
                }
                if (exits.size() + pending.size() >= limits.paths())
                    return Optional.of("Path limit reached");
            }
            if (exits.size() + pending.size() > limits.paths())
                return Optional.of("Path limit reached");
        }
        return Optional.empty();
    }

    private Result compare(final AsmSymbolic other) {
        return result(comparison(other).check());
    }

    private Solver comparison(final AsmSymbolic other) {
        final var witness = ctx.mkBVConst("observedByte", 64);
        final var same = new ArrayList<BoolExpr>();
        for (final var x : exits)
            for (final var y : other.exits)
                same.add(ctx.mkImplies(ctx.mkAnd(x.guard, y.guard), same(x, y, witness)));
        final var solver = solver();
        solver.add(new BoolExpr[]{ctx.mkBVUGE(initialSp, ctx.mkBV(privateBytes, 64)),
                ctx.mkNot(ctx.mkAnd(same.toArray(BoolExpr[]::new)))});
        return solver;
    }

    record Decision(Result result, String reason, AsmEmulator.State input) {}

    static Decision check(final AsmFlow original, final AsmFlow candidate, final AsmFlow.Limits limits) {
        try (final var ctx = new Context()) {
            final var a = new AsmSymbolic(ctx, original.entry(), 0);
            final var b = new AsmSymbolic(ctx, candidate.entry(), 0);
            final var stopped = a.explore(original, limits).map(reason -> "Original: " + reason)
                    .or(() -> b.explore(candidate, limits).map(reason -> "Candidate: " + reason));
            if (stopped.isPresent())
                return new Decision(Result.INCONCLUSIVE, stopped.get(), null);
            final var solver = a.comparison(b);
            return switch (solver.check()) {
                case UNSATISFIABLE -> new Decision(Result.EQUIVALENT, "UNSAT", null);
                case UNKNOWN -> new Decision(Result.INCONCLUSIVE, solver.getReasonUnknown(), null);
                case SATISFIABLE -> new Decision(Result.DIFFERENT, "SAT", a.input(solver.getModel(), b));
            };
        }
    }

    // Only the addresses touched by the two executions can influence a difference.
    // Evaluate the initial arrays, never the post-store expressions.
    private AsmEmulator.State input(final Model model, final AsmSymbolic other) {
        final var registers = new ArrayList<Long>();
        for (int i = 0; i < regs.length; i++) {
            final var initial = ctx.mkBVConst("r" + i, regs[i].getSortSize());
            registers.add(((BitVecNum) model.eval(initial, true)).getBigInteger().longValue());
        }
        final var initialFlags = new EnumMap<Flag, Boolean>(Flag.class);
        for (final var flag : Flag.values())
            initialFlags.put(flag, model.eval(ctx.mkBoolConst(flag.name()), true).isTrue());
        final var cells = new HashMap<Long, AsmMemoryImage.Cell>();
        final var addressSort = ctx.mkBitVecSort(64);
        final var bytes = ctx.mkArrayConst("memory", addressSort, ctx.mkBitVecSort(8));
        final var read = ctx.mkArrayConst("readable", addressSort, ctx.getBoolSort());
        final var write = ctx.mkArrayConst("writable", addressSort, ctx.getBoolSort());
        for (final var trace : List.of(accessed, other.accessed)) {
            for (final var expression : trace) {
                final var address = (BitVecNum) model.eval(expression, true);
                final long key = address.getBigInteger().longValue();
                if (cells.containsKey(key))
                    continue;
                final var value = (BitVecNum) model.eval(ctx.mkSelect(bytes, address), true);
                cells.put(key, new AsmMemoryImage.Cell((byte) value.getInt(),
                        model.eval(ctx.mkSelect(read, address), true).isTrue(),
                        model.eval(ctx.mkSelect(write, address), true).isTrue()));
            }
        }
        return new AsmEmulator.State(registers, initialFlags,
                new AsmMemoryImage(AsmMemoryImage.ZERO.fallback(), cells), null);
    }

    private static Result result(final Status status) {
        return switch (status) {
            case UNSATISFIABLE -> Result.EQUIVALENT;
            case SATISFIABLE -> Result.DIFFERENT;
            case UNKNOWN -> Result.INCONCLUSIVE;
        };
    }
}

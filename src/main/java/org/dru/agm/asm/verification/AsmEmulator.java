package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.instruction.AsmInstructions;
import org.dru.agm.asm.instruction.AsmStringOperation;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmEffects.Flag.*;
import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Concrete interpreter. A missing flag denotes an architecturally undefined result. */
public final class AsmEmulator {
    private AsmEmulator() {}

    public record State(List<Long> registers, Map<Flag, Boolean> flags, AsmMemoryImage memory,
                        AsmMemoryImage.Fault fault) {
        public State(final List<Long> registers, final Map<Flag, Boolean> flags) {
            this(registers, flags, AsmMemoryImage.ZERO, null);
        }

        public State {
            Objects.requireNonNull(memory);
            registers = List.copyOf(registers);
            flags = Map.copyOf(flags);
            if (registers.size() != 16)
                throw new IllegalArgumentException("Expected 16 GPR slots");
        }

        public static State random(final long seed) {
            final var rng = new Random(seed);
            final var flags = new EnumMap<Flag, Boolean>(Flag.class);
            for (final var f : Flag.values())
                flags.put(f, rng.nextBoolean());
            return new State(rng.longs(16).boxed().toList(), flags, AsmMemoryImage.random(rng.nextLong()), null);
        }
    }

    public record Difference(int trial, State input, State original, State replacement) {}

    public static Optional<Difference> compare(final AsmSequence original, final AsmSequence replacement,
                                                final long seed, final int trials) {
        if (!original.target().equals(replacement.target()) || trials <= 0)
            throw new IllegalArgumentException("Expected matching targets and positive trial count");
        final var rng = new Random(seed);
        for (int i = 0; i < trials; i++) {
            final var input = State.random(rng.nextLong());
            final var left = run(original, input);
            final var right = run(replacement, input);
            if (!left.equals(right))
                return Optional.of(new Difference(i, input, left, right));
        }
        return Optional.empty();
    }

    private static long mask(final int bits) {
        return -1L >>> (64 - bits);
    }

    private static long read(final List<Long> regs, final AsmRegister r) {
        return r == null ? 0 : (regs.get(r.index()) >>> r.bitOffset()) & mask(r.size().bits());
    }

    private static void write(final List<Long> regs, final AsmRegister r, final long value) {
        final long bits = mask(r.size().bits());
        final long preserved = r.size().bits() >= 32 ? 0 : regs.get(r.index()) & ~(bits << r.bitOffset());
        regs.set(r.index(), preserved | ((value & bits) << r.bitOffset()));
    }

    static long address(final AsmMemory m, final AsmMode mode, final List<Long> regs) {
        return (read(regs, m.base()) + read(regs, m.index()) * m.scale() + m.displacement())
                & mask(m.addressSizeIn(mode).bits());
    }

    public static boolean equivalent(final AsmSequence a, final AsmSequence b, final State input,
                                     final int privateBytes) {
        if (!a.target().equals(b.target()) || privateBytes < 0 || privateBytes > 65535)
            throw new IllegalArgumentException("Invalid target or private stack size");
        final long sp = read(input.registers, a.stackPointer());
        if (Long.compareUnsigned(sp, privateBytes) < 0)
            throw new IllegalArgumentException("Private stack wraps");
        for (int i = 1; i <= privateBytes; i++) {
            final var cell = input.memory.at(sp - i);
            if (!cell.readable() || !cell.writable())
                throw new IllegalArgumentException("Private stack must be readable and writable");
        }
        final var x = run(a, input);
        final var y = run(b, input);
        if (!x.registers.equals(y.registers) || !x.flags.equals(y.flags) || !Objects.equals(x.fault, y.fault))
            return false;
        final var addresses = new HashSet<>(x.memory.cells().keySet());
        addresses.addAll(y.memory.cells().keySet());
        return addresses.stream().allMatch(p -> Long.compareUnsigned(p - (sp - privateBytes), privateBytes) < 0
                || x.memory.at(p).equals(y.memory.at(p)));
    }

    /** Incomplete executions expose the last state for diagnostics only. */
    public record Execution(State state, String exit, int steps) {
        public boolean inconclusive() {
            return exit.equals("#inconclusive");
        }
    }

    public static Execution run(final AsmFlow flow, final State input, final AsmFlow.Limits limits) {
        var state = run(flow.entry(), input);
        int pc = 0;
        for (int steps = 0; ; steps++) {
            final var exit = flow.exit(pc);
            if (exit != null)
                return new Execution(state, exit, steps);
            if (steps == limits.steps())
                return new Execution(state, "#inconclusive", steps);
            final var step = flow.step(pc++);
            if (step.opcode() == RET)
                return new Execution(state, "#ret", steps + 1);
            if (step.operation() != null) {
                state = run(step.operation(), state);
                if (state.fault != null)
                    return new Execution(state, "#fault", steps + 1);
            } else if (step.opcode() == JMP) {
                pc = step.destination();
            } else {
                if (!state.flags.keySet().containsAll(step.reads()))
                    return new Execution(state, "#inconclusive", steps);
                if (AsmFlow.condition(step.opcode(), state.flags, a -> !a, (a, b) -> a || b, (a, b) -> a ^ b))
                    pc = step.destination();
            }
        }
    }

    /** Concrete string operations use a separate budget. A fault leaves completed iterations visible. */
    public static Execution runString(final AsmTarget target, final AsmInstructionNode instruction,
                                      final State input, final int maxIterations) {
        AsmInstructions.resolve(instruction, target);
        final var op = instruction.opcode();
        final var operation = AsmStringOperation.of(op);
        if (operation == null || !instruction.operands().isEmpty())
            throw new IllegalArgumentException("Expected a string operation");
        if (maxIterations < 0) throw new IllegalArgumentException("Negative iteration limit");
        final var initial = run(new AsmSequence(target, List.of()), input);
        final var regs = new ArrayList<>(initial.registers);
        var memory = initial.memory;
        var flags = initial.flags;
        final var width = instruction.implicitAddressSizeIn(target.mode());
        final var src = width.sourceIndex();
        final var dst = width.destinationIndex();
        final int bytes = operation.bytes();
        final long count = op.repeated() ? read(regs, width.counter()) : 1;
        int completed = 0;
        while (Long.compareUnsigned(completed, count) < 0) {
            if (completed == maxIterations || !flags.containsKey(DF)
                    || operation.kind() == AsmStringOperation.Kind.INS || operation.kind() == AsmStringOperation.Kind.OUTS)
                return new Execution(new State(regs, flags, memory, null), "#inconclusive", completed);
            final long source = read(regs, src);
            final long destination = read(regs, dst);
            try {
                final long value = operation.sourceIndex() ? memory.load(source, bytes) : read(regs, operation.accumulator());
                switch (operation.kind()) {
                    case MOVS, STOS -> memory = memory.store(destination, bytes, value);
                    case LODS -> write(regs, operation.accumulator(), value);
                    case SCAS, CMPS -> {
                        final long other = memory.load(destination, bytes);
                        final long sign = 1L << (bytes * 8 - 1);
                        final long difference = (value - other) & mask(bytes * 8);
                        final var result = new EnumMap<Flag, Boolean>(Flag.class);
                        result.put(DF, flags.get(DF));
                        result.put(CF, Long.compareUnsigned(value, other) < 0);
                        result.put(OF, ((value ^ other) & (value ^ difference) & sign) != 0);
                        result.put(SF, (difference & sign) != 0);
                        result.put(ZF, difference == 0);
                        result.put(AF, ((value ^ other ^ difference) & 16) != 0);
                        result.put(PF, Integer.bitCount((int) difference & 255) % 2 == 0);
                        flags = result;
                    }
                    default -> throw new AssertionError(op);
                }
            } catch (final AsmMemoryImage.Denied fault) {
                return new Execution(new State(regs, flags, memory, fault.fault), "#fault", completed);
            }
            final int step = flags.get(DF) ? -bytes : bytes;
            if (operation.sourceIndex()) write(regs, src, source + step);
            if (operation.destinationIndex()) write(regs, dst, destination + step);
            completed++;
            if (op.repeated()) {
                write(regs, width.counter(), count - completed);
                if (operation.compares() && flags.get(ZF) == op.name().startsWith("REPNE_")) break;
            }
        }
        return new Execution(new State(regs, flags, memory, null), "#end", completed);
    }

    public static State run(final AsmSequence sequence, final State input) {
        if (input.fault != null)
            throw new IllegalArgumentException("Faulted initial state");
        var memory = input.memory;
        final var sp = sequence.stackPointer();
        final var mode = sequence.target().mode();
        final var regs = new ArrayList<>(input.registers);
        if (sequence.target().mode() != AsmMode.BITS64)
            regs.replaceAll(value -> value & 0xffff_ffffL);
        final var flags = new EnumMap<Flag, Boolean>(Flag.class);
        flags.putAll(input.flags);
        for (final var n : sequence.code()) {
            final var op = n.opcode();
            if (op == CLD || op == STD) {
                flags.put(DF, op == STD);
                continue;
            }
            if (op == NOP)
                continue;
            if (op == MOV || op == LEA || op == PUSH || op == POP) {
                final var src = n.operands().getLast();
                final var dest = n.operands().getFirst();
                final long original = regs.get(sp.index());
                try {
                    final long value;
                    if (op == POP) {
                        final int bytes = sequence.stackBytes(dest);
                        value = memory.load(read(regs, sp), bytes);
                        // POP evaluates its destination after advancing the stack pointer.
                        write(regs, sp, read(regs, sp) + bytes);
                    } else if (src instanceof AsmMemory m) {
                        final long addr = address(m, mode, regs);
                        value = op == LEA ? addr : memory.load(addr, m.size().bytes());
                    } else {
                        value = src instanceof AsmRegister r ? read(regs, r) : ((AsmImmediate) src).value();
                    }
                    if (op == PUSH) {
                        final int bytes = sequence.stackBytes(src);
                        write(regs, sp, read(regs, sp) - bytes);
                        memory = memory.store(read(regs, sp), bytes, value);
                    } else if (dest instanceof AsmMemory m) {
                        memory = memory.store(address(m, mode, regs), m.size().bytes(), value);
                    } else {
                        write(regs, (AsmRegister) dest, value);
                    }
                } catch (final AsmMemoryImage.Denied fault) {
                    regs.set(sp.index(), original);
                    return new State(regs, flags, memory, fault.fault);
                }
                continue;
            }
            final var dst = (AsmRegister) n.operands().getFirst();
            final int width = dst.size().bits();
            final long mask = -1L >>> (64 - width);
            final long sign = 1L << (width - 1);
            final long old = regs.get(dst.index());
            final long x = (old >>> dst.bitOffset()) & mask;
            final long y = n.operands().getLast() instanceof AsmRegister r
                    ? (regs.get(r.index()) >>> r.bitOffset()) & mask
                    : ((AsmImmediate) n.operands().getLast()).value() & mask;
            if (op == IMUL) {
                final int shift = 64 - width;
                final long a = read(regs, (AsmRegister) n.operands().get(1)) << shift >> shift;
                final long b = y << shift >> shift;
                final long product = a * b;
                final boolean overflow = Math.multiplyHigh(a, b) != (product >> 63)
                        || (product << shift >> shift) != product;
                write(regs, dst, product & mask);
                flags.keySet().removeAll(List.of(AF, SF, PF, ZF));
                flags.put(CF, overflow);
                flags.put(OF, overflow);
                continue;
            }
            final long z = mask & switch (op) {
                case NOT -> ~x;
                case NEG -> -x;
                case INC -> x + 1;
                case DEC -> x - 1;
                case ADD -> x + y;
                case SUB, CMP -> x - y;
                case AND, TEST -> x & y;
                case OR -> x | y;
                case XOR -> x ^ y;
                default -> throw new AssertionError(op);
            };
            if (op != CMP && op != TEST)
                regs.set(dst.index(), width >= 32 ? z
                        : (old & ~(mask << dst.bitOffset())) | (z << dst.bitOffset()));
            if (op == NOT)
                continue;
            flags.put(ZF, z == 0);
            flags.put(SF, (z & sign) != 0);
            flags.put(PF, Integer.bitCount((int) z & 255) % 2 == 0);
            if (op == AND || op == TEST || op == XOR || op == OR) {
                flags.put(CF, false);
                flags.put(OF, false);
                flags.remove(AF);
            } else {
                final long a = op == NEG ? 0 : x;
                final long b = op == INC || op == DEC ? 1 : y;
                final boolean add = op == ADD || op == INC;
                if (op != INC && op != DEC)
                    flags.put(CF, add ? Long.compareUnsigned(z, a) < 0 : Long.compareUnsigned(a, b) < 0);
                flags.put(AF, ((a ^ b ^ z) & 16) != 0);
                flags.put(OF, ((add ? ~(a ^ b) : a ^ b) & (a ^ z) & sign) != 0);
            }
        }
        return new State(regs, flags, memory, null);
    }
}

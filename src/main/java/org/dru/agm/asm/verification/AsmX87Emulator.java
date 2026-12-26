package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmFloat80.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;

/** Straight-line x87 execution. Stop at the instruction raising an unmasked exception. */
public final class AsmX87Emulator {
    public enum Tag { VALID, ZERO, SPECIAL, EMPTY }
    public enum Outcome { COMPLETE, EXCEPTION, MEMORY_FAULT, INCONCLUSIVE }
    public record State(int control, int status, List<Optional<AsmFloat80>> slots) {
        public State {
            slots = List.copyOf(slots);
            if (slots.size() != 8 || ((control | status) & ~0xffff) != 0)
                throw new IllegalArgumentException("Invalid x87 state");
        }

        public static State empty(final int control) {
            return new State(control, 0, Collections.nCopies(8, Optional.empty()));
        }

        public int top() { return (status >>> 11) & 7; }

        public Optional<AsmFloat80> st(final int i) {
            return slots.get((top() + Objects.checkIndex(i, 8)) & 7);
        }

        public Tag tag(final int physical) {
            final var v = slots.get(physical).orElse(null);
            if (v == null)
                return Tag.EMPTY;
            if (v.zero())
                return Tag.ZERO;
            return v.exponent() == 0 || v.exponent() == 32767 || v.unsupported() ? Tag.SPECIAL : Tag.VALID;
        }

        public int tagWord() {
            int word = 0;
            for (int i = 0; i < 8; i++)
                word |= tag(i).ordinal() << (2 * i);
            return word;
        }
    }

    public record Execution(State fpu, AsmMemoryImage memory, Outcome outcome, int completed,
                            AsmMemoryImage.Fault fault) {}

    private final AsmFloat80[] slots = new AsmFloat80[8];
    private final int control;
    private final int rc;
    private final int precision;
    private final AsmMode mode;
    private final List<Long> registers;
    private int status;
    private int top;
    private AsmMemoryImage memory;
    private Outcome outcome = Outcome.COMPLETE;

    private AsmX87Emulator(final State initial, final AsmMode mode, final AsmEmulator.State input) {
        control = initial.control;
        rc = (control >>> 10) & 3;
        precision = switch ((control >>> 8) & 3) {
            case 0 -> 24;
            case 2 -> 53;
            case 3 -> 64;
            default -> 0;
        };
        status = initial.status & ~0x3800;
        top = initial.top();
        for (int i = 0; i < 8; i++)
            slots[i] = initial.slots.get(i).orElse(null);
        this.mode = mode;
        registers = input.registers();
        memory = input.memory();
        if (input.fault() != null)
            throw new IllegalArgumentException("Faulted input");
        if ((status & 0x80) != 0)
            outcome = Outcome.EXCEPTION;
    }

    public static Execution run(final AsmProgramNode program, final State initial, final AsmEmulator.State input) {
        var machine = new AsmX87Emulator(initial, program.target().mode(), input);
        int completed = 0;
        AsmMemoryImage.Fault fault = null;
        if (program.sections().size() != 1)
            throw new IllegalArgumentException("Expected one flat section");
        for (final var node : program.sections().getFirst().children()) {
            // FNINIT can clear an exception pending on entry. Execution stops at any new fault below.
            if (node instanceof AsmInstructionNode reset && reset.opcode() == FNINIT) {
                AsmInstructions.resolve(reset, program.target());
                final var cpu = new AsmEmulator.State(input.registers(), input.flags(), machine.memory, null);
                machine = new AsmX87Emulator(State.empty(0x037f), program.target().mode(), cpu);
                completed++;
                continue;
            }
            if (machine.outcome != Outcome.COMPLETE)
                break;
            if (!(node instanceof AsmInstructionNode n)) {
                machine.outcome = Outcome.INCONCLUSIVE;
                break;
            }
            AsmInstructions.resolve(n, program.target());
            final int previous = machine.status;
            try {
                machine.execute(n);
            } catch (final AsmMemoryImage.Denied denied) {
                machine.status = previous;
                fault = denied.fault;
                machine.outcome = Outcome.MEMORY_FAULT;
            }
            if (machine.outcome != Outcome.COMPLETE)
                break;
            completed++;
        }
        final var state = new State(machine.control, machine.status | machine.top << 11,
                Arrays.stream(machine.slots).map(Optional::ofNullable).toList());
        return new Execution(state, machine.memory, machine.outcome, completed, fault);
    }

    private boolean raise(final int flags) {
        status |= flags;
        if ((flags & ~control & 63) == 0)
            return false;
        status |= 0x8080;
        outcome = Outcome.EXCEPTION;
        return true;
    }

    private AsmFloat80 read(final int index) {
        final var value = slots[(top + index) & 7];
        if (value != null)
            return value;
        raise(INVALID | 0x40);
        return INDEFINITE;
    }

    private void push(final AsmFloat80 value) {
        final int next = (top - 1) & 7;
        if (slots[next] != null) {
            if (raise(INVALID | 0x240))
                return;
            slots[next] = INDEFINITE;
        } else {
            slots[next] = value;
        }
        top = next;
    }

    private void pop() {
        slots[top] = null;
        top = (top + 1) & 7;
    }

    private long address(final AsmMemory m) {
        return AsmEmulator.address(m, mode, registers);
    }

    private AsmFloat80 load(final AsmMemory m, final boolean integer) {
        final long addr = address(m);
        if (m.size() == TWORD) {
            final long significand = memory.load(addr, 8);
            return new AsmFloat80((int) memory.load(addr + 8, 2), significand);
        }
        final long raw = memory.load(addr, m.size().bytes());
        if (integer) {
            final int shift = 64 - m.size().bits();
            return fromLong(raw << shift >> shift);
        }
        final int p = m.size() == DWORD ? 24 : 53;
        final var value = decode(raw, p);
        if (value.signaling()) {
            raise(INVALID);
            return value.quiet();
        }
        if (!value.zero() && value.exponent() < 16383 - (p == 24 ? 126 : 1022))
            raise(DENORMAL);
        return value;
    }

    private boolean accept(final Result result, final boolean store) {
        if (result.increment())
            status |= 0x200;
        final int flags = result.flags();
        if ((flags & (OVERFLOW | UNDERFLOW) & ~control) != 0) {
            if (!store) {
                // A trap response in a register uses an exponent biased by +/-24576.
                outcome = Outcome.INCONCLUSIVE;
            } else {
                raise(flags & (OVERFLOW | UNDERFLOW));
            }
            return false;
        }
        return !raise(flags) || (flags & ~control & 63) == INEXACT;
    }

    private void store(final AsmMemory m, final AsmFloat80 value) {
        final long addr = address(m);
        if (m.size() == TWORD) {
            memory = memory.store(addr, 8, value.significand()).store(addr + 8, 2, value.signExponent());
        } else {
            final int p = m.size() == DWORD ? 24 : 53;
            final var result = value.narrow(p, rc);
            if (accept(result, true))
                memory = memory.store(addr, m.size().bytes(), result.value().encode(p));
        }
    }

    private void execute(final AsmInstructionNode n) {
        final var op = n.opcode();
        final var args = n.operands();
        if (args.stream().anyMatch(a -> a instanceof AsmMemory m && (m.symbol() != null || m.base() == AsmRegister.RIP))) {
            outcome = Outcome.INCONCLUSIVE;
            return;
        }
        status &= ~0x200;
        switch (op) {
            case FTST -> {
                final var value = read(0);
                if (outcome != Outcome.COMPLETE) return;
                final boolean unordered = value.nan() || value.unsupported();
                if (unordered && raise(INVALID)) return;
                if (value.exponent() == 0 && !value.zero() && raise(DENORMAL)) return;
                final int comparison = unordered ? 0x4500 : value.zero() ? 0x4000 : value.negative() ? 0x100 : 0;
                status = (status & ~0x4500) | comparison;
            }
            case FLD1, FLDZ -> push(op == FLD1 ? ONE : ZERO);
            case FLD, FILD -> {
                final var value = args.getFirst() instanceof AsmRegister r ? read(r.index())
                        : load((AsmMemory) args.getFirst(), op == FILD);
                if (outcome == Outcome.COMPLETE || (status & ~control & 63) == DENORMAL)
                    push(value);
            }
            case FISTP -> {
                final var value = read(0);
                if (outcome != Outcome.COMPLETE)
                    return;
                final var m = (AsmMemory) args.getFirst();
                final var result = value.integer(m.size().bits(), rc);
                if (result.increment())
                    status |= 0x200;
                if (!raise(result.flags()) || result.flags() == INEXACT) {
                    memory = memory.store(address(m), m.size().bytes(), result.value());
                    pop();
                }
            }
            case FST, FSTP -> {
                final var value = read(0);
                if (outcome != Outcome.COMPLETE)
                    return;
                if (args.getFirst() instanceof AsmRegister r)
                    slots[(top + r.index()) & 7] = value;
                else
                    store((AsmMemory) args.getFirst(), value);
                if (op == FSTP && (outcome == Outcome.COMPLETE || (status & ~control & 63) == INEXACT))
                    pop();
            }
            case FXCH -> {
                final int i = ((AsmRegister) args.getFirst()).index();
                final var a = read(0);
                final var b = read(i);
                if (outcome == Outcome.COMPLETE) {
                    slots[top] = b;
                    slots[(top + i) & 7] = a;
                }
            }
            case FABS, FCHS -> {
                final var value = read(0);
                if (outcome == Outcome.COMPLETE)
                    slots[top] = op == FABS ? signed(value, false) : value.negate();
            }
            case FADD, FSUB, FSUBR, FMUL, FDIV, FDIVR, FADDP, FSUBP, FSUBRP, FMULP, FDIVP, FDIVRP ->
                    calculate(n);
            default -> outcome = Outcome.INCONCLUSIVE;
        }
    }

    private void calculate(final AsmInstructionNode n) {
        final var args = n.operands();
        final var op = n.opcode();
        if (precision == 0) {
            outcome = Outcome.INCONCLUSIVE;
            return;
        }
        final int dst = args.getFirst() instanceof AsmRegister r ? r.index() : 0;
        final var left = read(dst);
        final var right = args.getLast() instanceof AsmRegister r ? read(r.index()) : load((AsmMemory) args.getLast(), false);
        if (outcome != Outcome.COMPLETE)
            return;
        final boolean reverse = op == FSUBR || op == FSUBRP || op == FDIVR || op == FDIVRP;
        final char operation = switch (op) {
            case FADD, FADDP -> '+';
            case FMUL, FMULP -> '*';
            case FSUB, FSUBP, FSUBR, FSUBRP -> '-';
            default -> '/';
        };
        final var result = arithmetic(reverse ? right : left, reverse ? left : right, operation, precision, rc);
        if ((left.subnormal() || right.subnormal()) && !result.value().nan()
                && (result.flags() & DIV_ZERO) == 0 && raise(DENORMAL))
            return;
        if (accept(result, false)) {
            slots[(top + dst) & 7] = result.value();
            if (op == FADDP || op == FSUBP || op == FSUBRP || op == FMULP || op == FDIVP || op == FDIVRP)
                pop();
        }
    }
}

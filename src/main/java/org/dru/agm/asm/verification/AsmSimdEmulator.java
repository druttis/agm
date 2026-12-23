package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.math.BigInteger;
import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegisterFamily.*;

/** Flat legacy SSE/SSE2 code. Bit zero denotes the low bit of the first element. */
public final class AsmSimdEmulator {
    public static final int DEFAULT_MXCSR = 0x1f80;
    public record State(AsmEmulator.State cpu, List<BigInteger> xmm, int mxcsr) {
        public State {
            Objects.requireNonNull(cpu);
            xmm = List.copyOf(xmm);
            if (xmm.size() != 16 || xmm.stream().anyMatch(x -> x.signum() < 0 || x.bitLength() > 128)
                    || (mxcsr & ~0xffff) != 0)
                throw new IllegalArgumentException("Expected 16 unsigned 128-bit registers and a 16-bit MXCSR");
        }

        public static State random(final long seed) {
            final var rng = new Random(seed);
            final var registers = new ArrayList<BigInteger>();
            for (int i = 0; i < 16; i++)
                registers.add(new BigInteger(128, rng));
            return new State(AsmEmulator.State.random(seed), registers, DEFAULT_MXCSR);
        }
    }

    public enum Outcome { COMPLETE, ALIGNMENT_FAULT, MEMORY_FAULT, SIMD_EXCEPTION, INCONCLUSIVE }
    public record Execution(State state, Outcome outcome, int completed, AsmMemoryImage.Fault fault) {}

    private final AsmTarget target;
    private AsmEmulator.State cpu;
    private final List<BigInteger> xmm;
    private int mxcsr;
    private Outcome outcome = Outcome.COMPLETE;
    private AsmMemoryImage.Fault fault;

    private AsmSimdEmulator(final AsmTarget target, final State initial) {
        this.target = target;
        cpu = AsmEmulator.run(new AsmSequence(target, List.of()), initial.cpu);
        xmm = new ArrayList<>(initial.xmm);
        mxcsr = initial.mxcsr;
    }

    public static Execution run(final AsmProgramNode program, final State initial) {
        if (program.sections().size() != 1)
            throw new IllegalArgumentException("Expected one flat section");
        final var machine = new AsmSimdEmulator(program.target(), initial);
        int completed = 0;
        for (final var node : program.sections().getFirst().children()) {
            if (!(node instanceof AsmInstructionNode n)) {
                machine.outcome = Outcome.INCONCLUSIVE;
                break;
            }
            AsmInstructions.resolve(n, program.target());
            try {
                machine.execute(n);
            } catch (final AsmMemoryImage.Denied denied) {
                machine.fault = denied.fault;
                machine.outcome = Outcome.MEMORY_FAULT;
            }
            if (machine.outcome != Outcome.COMPLETE)
                break;
            completed++;
        }
        return new Execution(new State(machine.cpu, machine.xmm, machine.mxcsr),
                machine.outcome, completed, machine.fault);
    }

    public enum Comparison { MATCH, DIFFERENT, INCONCLUSIVE }

    public static Comparison compare(final AsmProgramNode original, final AsmProgramNode replacement,
                                              final State input) {
        if (!original.target().equals(replacement.target()))
            throw new IllegalArgumentException("Targets differ");
        final var a = run(original, input);
        final var b = run(replacement, input);
        if (a.outcome == Outcome.INCONCLUSIVE || b.outcome == Outcome.INCONCLUSIVE)
            return Comparison.INCONCLUSIVE;
        return a.outcome == b.outcome && a.state.equals(b.state) && Objects.equals(a.fault, b.fault)
                ? Comparison.MATCH : Comparison.DIFFERENT;
    }

    private static BigInteger mask(final int width) {
        return BigInteger.ONE.shiftLeft(width).subtract(BigInteger.ONE);
    }

    private static BigInteger lane(final BigInteger bits, final int index, final int width) {
        return bits.shiftRight(index * width).and(mask(width));
    }

    private BigInteger load(final long address, final int bytes) {
        final long low = cpu.memory().load(address, Math.min(bytes, 8));
        final var value = BigInteger.valueOf(low).and(mask(64));
        if (bytes <= 8)
            return value;
        final var high = BigInteger.valueOf(cpu.memory().load(address + 8, 8)).and(mask(64));
        return high.shiftLeft(64).or(value);
    }

    private void store(final long address, final int bytes, final BigInteger value) {
        var memory = cpu.memory().store(address, Math.min(bytes, 8), value.longValue());
        if (bytes > 8)
            memory = memory.store(address + 8, 8, value.shiftRight(64).longValue());
        cpu = new AsmEmulator.State(cpu.registers(), cpu.flags(), memory, null);
    }

    private void execute(final AsmInstructionNode n) {
        final var args = n.operands();
        if (args.stream().noneMatch(a -> a instanceof AsmRegister r && r.family() == XMM)) {
            final AsmSequence sequence;
            try {
                sequence = new AsmSequence(target, List.of(n));
            } catch (final IllegalArgumentException unsupported) {
                outcome = Outcome.INCONCLUSIVE;
                return;
            }
            cpu = AsmEmulator.run(sequence, cpu);
            if (cpu.fault() != null) {
                outcome = Outcome.MEMORY_FAULT;
                fault = cpu.fault();
            }
            return;
        }
        final var op = n.opcode();
        final var dst = args.getFirst();
        final var src = args.get(1);
        final var mem = dst instanceof AsmMemory ? dst : src;
        long address = 0;
        if (mem instanceof AsmMemory m) {
            if (m.symbol() != null || m.base() == AsmRegister.RIP) {
                outcome = Outcome.INCONCLUSIVE;
                return;
            }
            address = AsmEmulator.address(m, target.mode(), cpu.registers());
            if (m.size().bytes() == 16 && (address & 15) != 0 && op != MOVDQU && op != MOVUPS && op != MOVUPD) {
                outcome = Outcome.ALIGNMENT_FAULT;
                fault = new AsmMemoryImage.Fault(address, dst == m);
                return;
            }
        }
        final var b = switch (src) {
            case AsmMemory m -> load(address, m.size().bytes());
            case AsmRegister r -> r.family() == XMM ? xmm.get(r.index())
                    : BigInteger.valueOf(cpu.registers().get(r.index())).and(mask(r.size().bits()));
            default -> throw new IllegalArgumentException("Expected register or memory");
        };
        if (dst instanceof AsmMemory m) {
            store(address, m.size().bytes(), b);
            return;
        }
        final var reg = (AsmRegister) dst;
        final int index = reg.index();
        if (reg.family() == GPR) {
            final var regs = new ArrayList<>(cpu.registers());
            regs.set(index, b.and(mask(reg.size().bits())).longValue());
            cpu = new AsmEmulator.State(regs, cpu.flags(), cpu.memory(), null);
            return;
        }
        final var a = xmm.get(index);
        final var result = switch (op) {
            case MOVDQA, MOVDQU, MOVAPS, MOVUPS, MOVAPD, MOVUPD -> b;
            case MOVD, MOVQ -> b.and(mask(op == MOVD ? 32 : 64));
            case MOVSS, MOVSD -> {
                final var low = mask(op == MOVSS ? 32 : 64);
                yield src instanceof AsmMemory ? b : a.andNot(low).or(b.and(low));
            }
            case PXOR, XORPS, XORPD -> a.xor(b);
            case POR, ORPS, ORPD -> a.or(b);
            case PAND, ANDPS, ANDPD -> a.and(b);
            case PADDB, PADDW, PADDD, PSUBB, PSUBW, PSUBD, PMULLW -> packed(op, a, b);
            case SHUFPS, SHUFPD, PSHUFD -> shuffle(op, a, b, (int) ((AsmImmediate) args.getLast()).value());
            default -> floating(op, a, b);
        };
        if (outcome == Outcome.COMPLETE)
            xmm.set(index, result);
    }

    private static BigInteger packed(final AsmOpcode op, final BigInteger a, final BigInteger b) {
        final int width = switch (op) {
            case PADDB, PSUBB -> 8;
            case PADDD, PSUBD -> 32;
            default -> 16;
        };
        var result = BigInteger.ZERO;
        for (int i = 0; i < 128 / width; i++) {
            final var x = lane(a, i, width);
            final var y = lane(b, i, width);
            final var value = switch (op) {
                case PADDB, PADDW, PADDD -> x.add(y);
                case PMULLW -> x.multiply(y);
                default -> x.subtract(y);
            };
            result = result.or(value.and(mask(width)).shiftLeft(width * i));
        }
        return result;
    }

    private static BigInteger shuffle(final AsmOpcode op, final BigInteger a, final BigInteger b, final int control) {
        final int width = op == SHUFPD ? 64 : 32;
        final int bits = op == SHUFPD ? 1 : 2;
        var result = BigInteger.ZERO;
        for (int i = 0; i < 128 / width; i++) {
            final var source = op == PSHUFD || i * width >= 64 ? b : a;
            final int from = (control >>> (bits * i)) & ((1 << bits) - 1);
            result = result.or(lane(source, from, width).shiftLeft(width * i));
        }
        return result;
    }

    private BigInteger floating(final AsmOpcode op, final BigInteger a, final BigInteger b) {
        final int width = switch (op) {
            case ADDSS, SUBSS, MULSS, DIVSS, MINSS, MAXSS, SQRTSS, COMISS, UCOMISS,
                 ADDPS, SUBPS, MULPS, DIVPS, MINPS, MAXPS, SQRTPS -> 32;
            default -> 64;
        };
        final int count = switch (op) {
            case ADDPS, SUBPS, MULPS, DIVPS, MINPS, MAXPS, SQRTPS,
                 ADDPD, SUBPD, MULPD, DIVPD, MINPD, MAXPD, SQRTPD -> 128 / width;
            default -> 1;
        };
        final var fp = new AsmSimdFloat(width, mxcsr);
        int raised = 0;
        var result = a.andNot(mask(count * width));
        for (int i = 0; i < count; i++) {
            final var value = fp.apply(op, lane(a, i, width).longValue(), lane(b, i, width).longValue());
            raised |= value.flags();
            result = result.or(BigInteger.valueOf(value.bits()).and(mask(width)).shiftLeft(i * width));
        }
        final int unmasked = raised & ~(mxcsr >>> 7);
        if ((unmasked & 7) != 0)
            raised &= 7;
        mxcsr |= raised;
        if (unmasked != 0) {
            outcome = Outcome.SIMD_EXCEPTION;
            return a;
        }
        if (op == COMISS || op == COMISD || op == UCOMISS || op == UCOMISD) {
            final var flags = new EnumMap<Flag, Boolean>(Flag.class);
            flags.putAll(cpu.flags());
            for (final var flag : AsmEffects.ARITHMETIC)
                flags.put(flag, false);
            flags.put(Flag.CF, result.testBit(0));
            flags.put(Flag.PF, result.testBit(1));
            flags.put(Flag.ZF, result.testBit(2));
            cpu = new AsmEmulator.State(cpu.registers(), flags, cpu.memory(), null);
            return a;
        }
        return result;
    }
}

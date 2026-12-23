package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Forward integer facts. Unknown writes invalidate only the affected lanes. */
public record AsmValues(Map<Integer, State> before, Map<Integer, State> after) {
    private static final State UNKNOWN = new State(Map.of(), Set.of());

    public record Copy(AsmRegister destination, AsmRegister source) {}

    public record State(Map<Integer, AsmKnownBits> families, Set<Copy> copies) {
        public State {
            families = Map.copyOf(families);
            copies = Set.copyOf(copies);
        }

        public AsmKnownBits bits(final AsmRegister reg) {
            if (reg.family() != AsmRegisterFamily.GPR)
                throw new IllegalArgumentException("Expected general purpose register");
            final var parent = families.getOrDefault(reg.index(), new AsmKnownBits(64, 0, 0));
            return new AsmKnownBits(reg.size().bits(), parent.zeros() >>> reg.bitOffset(),
                    parent.ones() >>> reg.bitOffset());
        }

        public OptionalLong constant(final AsmRegister reg) {
            return bits(reg).constant();
        }

        private State join(final State other) {
            final var merged = new HashMap<Integer, AsmKnownBits>();
            families.forEach((index, value) -> {
                if (other.families.containsKey(index)) {
                    final var common = value.join(other.families.get(index));
                    if ((common.ones() | common.zeros()) != 0)
                        merged.put(index, common);
                }
            });
            final var same = new HashSet<>(copies);
            same.retainAll(other.copies);
            return new State(merged, same);
        }
    }

    public static AsmValues analyze(final AsmControlFlow graph) {
        return analyze(graph, graph.entries());
    }

    static AsmValues analyze(final AsmControlFlow graph, final Set<Integer> roots) {
        final var result = AsmForward.solve(graph, roots, ignored -> UNKNOWN, State::join,
                (i, state) -> transfer(graph.sites().get(i), graph.program().target().mode(), state));
        return new AsmValues(result.before(), result.after());
    }

    private static State transfer(final AsmControlFlow.Site site, final AsmMode mode, final State in) {
        if (site.effects().flow() == AsmEffects.Flow.CALL)
            return UNKNOWN;
        final var node = site.node();
        final var values = new HashMap<>(in.families());
        final var copies = new HashSet<>(in.copies());
        for (final var dst : site.effects().writes()) {
            if (dst.family() != AsmRegisterFamily.GPR)
                continue;
            copies.removeIf(c -> dst.overlaps(c.destination()) || dst.overlaps(c.source()));
            final int width = dst.size().bits();
            final boolean widen = width == 32 && mode == AsmMode.BITS64;
            final long keep = widen ? 0 : ~(AsmKnownBits.mask(width) << dst.bitOffset());
            final var old = values.getOrDefault(dst.index(), new AsmKnownBits(64, 0, 0));
            final var value = evaluate(node, dst, in);
            final long high = widen ? 0xffff_ffff_0000_0000L : 0;
            final var parent = new AsmKnownBits(64, (old.zeros() & keep) | high | (value.zeros() << dst.bitOffset()),
                    (old.ones() & keep) | (value.ones() << dst.bitOffset()));
            if ((parent.zeros() | parent.ones()) == 0)
                values.remove(dst.index());
            else
                values.put(dst.index(), parent);
        }
        if (node.opcode() == MOV && node.operands().getFirst() instanceof AsmRegister dst
                && node.operands().getLast() instanceof AsmRegister src && dst != src) {
            copies.add(new Copy(dst, src));
            for (final var copy : in.copies())
                if (copy.destination() == src && !dst.overlaps(copy.source()))
                    copies.add(new Copy(dst, copy.source()));
        }
        final var result = new State(values, copies);
        // A zero repeat count can leave the original index and count intact.
        return node.opcode() == REP_STOSD ? result.join(in) : result;
    }

    private static AsmKnownBits evaluate(final AsmInstructionNode node, final AsmRegister dst, final State in) {
        final int width = dst.size().bits();
        final var unknown = new AsmKnownBits(width, 0, 0);
        final var args = node.operands();
        if (args.isEmpty() || args.getFirst() != dst)
            return unknown;
        final var a = in.bits(dst);
        final var b = switch (args.getLast()) {
            case AsmImmediate i -> AsmKnownBits.constant(width, i.value());
            case AsmRegister r when r.family() == AsmRegisterFamily.GPR -> in.bits(r);
            default -> unknown;
        };
        final var op = node.opcode();
        if ((op == XOR || op == SUB) && args.getLast() == dst)
            return AsmKnownBits.constant(width, 0);
        return switch (op) {
            case MOV -> b;
            case MOVZX, MOVSX, MOVSXD -> {
                if (args.getLast() instanceof AsmMemory mem)
                    yield new AsmKnownBits(mem.size().bits(), 0, 0).extend(width, op != MOVZX);
                yield b.extend(width, op != MOVZX);
            }
            case AND -> new AsmKnownBits(width, a.zeros() | b.zeros(), a.ones() & b.ones());
            case OR -> new AsmKnownBits(width, a.zeros() & b.zeros(), a.ones() | b.ones());
            case XOR -> new AsmKnownBits(width, (a.zeros() & b.zeros()) | (a.ones() & b.ones()),
                    (a.zeros() & b.ones()) | (a.ones() & b.zeros()));
            case NOT -> new AsmKnownBits(width, a.ones(), a.zeros());
            case INC, DEC, NEG, ADD, SUB -> {
                if (a.constant().isEmpty() || b.constant().isEmpty())
                    yield unknown;
                final long x = a.ones();
                yield AsmKnownBits.constant(width, switch (op) {
                    case INC -> x + 1;
                    case DEC -> x - 1;
                    case NEG -> -x;
                    case ADD -> x + b.ones();
                    default -> x - b.ones();
                });
            }
            default -> unknown;
        };
    }
}

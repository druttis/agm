package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmEffects.Flag.*;
import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Must facts. Each edge refines the outgoing state before it is joined at its destination. */
public record AsmPathFacts(Map<Integer, State> before, Map<Integer, State> after) {
    private static final State UNKNOWN = new State(Map.of(), Map.of(), Optional.empty(), Map.of());

    /** Inclusive unsigned interval of register bit patterns. */
    public record Range(long min, long max) {
        public Range {
            if (Long.compareUnsigned(min, max) > 0) throw new IllegalArgumentException("Empty range");
        }

        private Range hull(final Range other) {
            return new Range(Long.compareUnsigned(min, other.min) < 0 ? min : other.min,
                    Long.compareUnsigned(max, other.max) > 0 ? max : other.max);
        }

        private Range restrict(final long low, final long high) {
            if (Long.compareUnsigned(low, max) > 0 || Long.compareUnsigned(high, min) < 0) return null;
            return new Range(Long.compareUnsigned(low, min) > 0 ? low : min,
                    Long.compareUnsigned(high, max) < 0 ? high : max);
        }
    }

    public record Comparison(AsmOpcode opcode, AsmRegister left, AsmOperand right) {
        public boolean matches(final AsmInstructionNode node) {
            return node.opcode() == opcode && node.operands().equals(List.of(left, right));
        }

        private boolean uses(final AsmRegister write) {
            return left.overlaps(write) || right instanceof AsmRegister r && r.overlaps(write);
        }
    }

    public record State(Map<AsmRegister, Range> ranges, Map<Flag, Boolean> flags, Optional<Comparison> comparison,
                        Map<AsmRegister, AsmMemory> addresses) {
        public State {
            ranges = Map.copyOf(ranges);
            flags = Map.copyOf(flags);
            addresses = Map.copyOf(addresses);
        }

        public Range range(final AsmRegister r) {
            if (r.family() != AsmRegisterFamily.GPR) throw new IllegalArgumentException("Expected a GPR");
            return ranges.getOrDefault(r, new Range(0, AsmKnownBits.mask(r.size().bits())));
        }

        private State join(final State other) {
            final var common = new HashMap<>(ranges);
            common.keySet().retainAll(other.ranges.keySet());
            common.replaceAll((r, range) -> range.hull(other.ranges.get(r)));
            final var known = new HashMap<>(flags);
            known.entrySet().retainAll(other.flags.entrySet());
            final var shared = new HashMap<>(addresses);
            shared.entrySet().retainAll(other.addresses.entrySet());
            return new State(common, known, comparison.equals(other.comparison) ? comparison : Optional.empty(), shared);
        }
    }

    public static AsmPathFacts analyze(final AsmControlFlow graph) {
        final var result = AsmForward.solve(graph, graph.entries(), i -> UNKNOWN, State::join,
                (i, in) -> transfer(graph.sites().get(i), in), AsmPathFacts::edge);
        return new AsmPathFacts(result.before(), result.after());
    }

    private static State transfer(final AsmControlFlow.Site site, final State in) {
        final var e = site.effects();
        if (e.flow() == AsmEffects.Flow.CALL) return UNKNOWN;
        final var ranges = new HashMap<>(in.ranges);
        final var flags = new HashMap<>(in.flags);
        final var addresses = new HashMap<>(in.addresses);
        var comparison = in.comparison;
        for (final var write : e.writes()) {
            ranges.keySet().removeIf(write::overlaps);
            addresses.entrySet().removeIf(a -> write.overlaps(a.getKey()) || dependsOn(a.getValue(), write));
            if (comparison.isPresent() && comparison.get().uses(write)) comparison = Optional.empty();
        }
        flags.keySet().removeAll(e.flagsWritten());
        flags.keySet().removeAll(e.flagsUndefined());
        if (!Collections.disjoint(e.flagsWritten(), AsmEffects.ARITHMETIC)
                || !Collections.disjoint(e.flagsUndefined(), AsmEffects.ARITHMETIC))
            comparison = Optional.empty();
        final var op = site.node().opcode();
        final var args = site.node().operands();
        if (op == CLC || op == STC) flags.put(CF, op == STC);
        if (op == CLD || op == STD) flags.put(DF, op == STD);
        if (args.size() == 2 && args.getFirst() instanceof AsmRegister r) {
            final var rhs = args.getLast();
            if ((op == CMP || op == TEST) && (rhs instanceof AsmRegister || rhs instanceof AsmImmediate)) {
                comparison = Optional.of(new Comparison(op, r, rhs));
                if (op == TEST) {
                    flags.put(CF, false);
                    flags.put(OF, false);
                }
            }
            if (op == LEA && rhs instanceof AsmMemory m && m.symbol() == null
                    && m.base() != AsmRegister.RIP && !dependsOn(m, r)) addresses.put(r, m);
            if (op == MOV && rhs instanceof AsmImmediate imm) {
                final long value = imm.value() & AsmKnownBits.mask(r.size().bits());
                ranges.put(r, new Range(value, value));
            } else if (op == MOV && rhs instanceof AsmRegister src && in.ranges.containsKey(src))
                ranges.put(r, in.ranges.get(src));
        }
        return new State(ranges, flags, comparison, addresses);
    }

    private static boolean dependsOn(final AsmMemory m, final AsmRegister r) {
        return m.base() != null && r.overlaps(m.base()) || m.index() != null && r.overlaps(m.index());
    }

    private enum Relation { EQ, NE, LT, GE, GT, LE }

    private static State edge(final AsmControlFlow.Site site, final int next, final State out) {
        if (site.effects().flow() != AsmEffects.Flow.BRANCH || site.target() == null
                || site.successors().size() != 2) return out;
        final boolean taken = site.target() == next;
        final var op = site.node().opcode();
        final var single = switch (op) {
            case JS, JNS -> SF;
            case JO, JNO -> OF;
            case JP, JNP -> PF;
            default -> null;
        };
        if (single != null) {
            final var known = new HashMap<>(out.flags);
            final boolean value = (op == JS || op == JO || op == JP) == taken;
            if (known.containsKey(single) && known.get(single) != value) return null;
            known.put(single, value);
            return new State(out.ranges, known, out.comparison, out.addresses);
        }
        final var relation = switch (site.node().opcode()) {
            case JE, JZ -> taken ? Relation.EQ : Relation.NE;
            case JNE, JNZ -> taken ? Relation.NE : Relation.EQ;
            case JB, JC -> taken ? Relation.LT : Relation.GE;
            case JAE, JNC -> taken ? Relation.GE : Relation.LT;
            case JA -> taken ? Relation.GT : Relation.LE;
            case JBE -> taken ? Relation.LE : Relation.GT;
            default -> null;
        };
        if (relation == null) return out;
        final var flags = new HashMap<>(out.flags);
        switch (relation) {
            case EQ, NE -> flags.put(ZF, relation == Relation.EQ);
            case LT, GE -> flags.put(CF, relation == Relation.LT);
            case GT -> { flags.put(CF, false); flags.put(ZF, false); }
            case LE -> { }
        }
        final var ranges = new HashMap<>(out.ranges);
        if (out.comparison.isPresent()) {
            final var c = out.comparison.get();
            final var r = c.left;
            final long max = AsmKnownBits.mask(r.size().bits());
            final long k;
            if (c.opcode == CMP && c.right instanceof AsmImmediate imm) k = imm.value() & max;
            else if (c.opcode == TEST && c.right == r) k = 0;
            else return new State(ranges, flags, out.comparison, out.addresses);
            final var old = out.range(r);
            final var refined = switch (relation) {
                case EQ -> old.restrict(k, k);
                case NE -> k == old.min && k == old.max ? null
                        : k == old.min ? new Range(k + 1, old.max)
                        : k == old.max ? new Range(old.min, k - 1) : old;
                case LT -> k == 0 ? null : old.restrict(0, k - 1);
                case GE -> old.restrict(k, max);
                case GT -> k == max ? null : old.restrict(k + 1, max);
                case LE -> old.restrict(0, k);
            };
            if (refined == null) return null;
            ranges.put(r, refined);
        }
        return new State(ranges, flags, out.comparison, out.addresses);
    }
}

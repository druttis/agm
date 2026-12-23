package org.dru.agm.asm.analysis;

import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

/** Byte offsets relative to the incoming stack pointer of one entry. */
public record AsmStackAnalysis(Map<Integer, State> before, Map<Integer, State> after,
                               Map<Integer, Slot> slots, Map<Integer, Slot> implicitSlots) {
    public record Offset(int entry, long bytes) {}
    public record State(Optional<Offset> stack, Optional<Offset> frame) {
        private static final State UNKNOWN = new State(Optional.empty(), Optional.empty());

        private State join(final State other) {
            return new State(stack.equals(other.stack) ? stack : Optional.empty(),
                    frame.equals(other.frame) ? frame : Optional.empty());
        }
    }

    public record Slot(Offset offset, int bytes, int addressBits) {
        public AsmMemoryAlias compare(final Slot other) {
            if (offset.entry != other.offset.entry || addressBits != other.addressBits)
                return AsmMemoryAlias.MAY_ALIAS;
            return AsmMemoryAlias.ranges(offset.bytes, bytes, other.offset.bytes, other.bytes, addressBits);
        }
    }

    private record Model(AsmRegister sp, AsmRegister bp) {
        private Optional<Offset> shift(final Optional<Offset> base, final long delta) {
            return base.map(o -> {
                final int shift = 64 - sp.size().bits();
                return new Offset(o.entry, (o.bytes + delta) << shift >> shift);
            });
        }

        private Optional<Offset> address(final State state, final AsmMemory memory) {
            if (memory.index() != null || memory.symbol() != null)
                return Optional.empty();
            final var base = memory.base() == sp ? state.stack : memory.base() == bp ? state.frame : Optional.<Offset>empty();
            return shift(base, memory.displacement());
        }

        private State transfer(final AsmControlFlow.Site site, final State in) {
            final var node = site.node();
            final var op = node.opcode();
            final var args = node.operands();
            final var writes = site.effects().writes();
            if (site.effects().flow() == AsmEffects.Flow.CALL)
                return State.UNKNOWN;
            var stack = writes.stream().anyMatch(sp::overlaps) ? Optional.<Offset>empty() : in.stack;
            var frame = writes.stream().anyMatch(bp::overlaps) ? Optional.<Offset>empty() : in.frame;
            final int delta = implicitDelta(op);
            if (delta != 0) stack = shift(in.stack, delta);
            if (op == PUSH || op == POP || op == RET) {
                final var operand = args.isEmpty() ? null : args.getFirst();
                final int bytes = switch (operand) {
                    case AsmRegister r -> r.size().bytes();
                    case AsmMemory m -> m.size().bytes();
                    case null, default -> sp.size().bytes();
                };
                final long adjustment = op == RET && operand instanceof AsmImmediate i ? i.value() & 0xffffL : 0;
                if (!(op == POP && operand instanceof AsmRegister r && sp.overlaps(r)))
                    stack = shift(in.stack, (op == PUSH ? -bytes : bytes) + adjustment);
            } else if (!args.isEmpty() && (args.getFirst() == sp || args.getFirst() == bp)) {
                final boolean isStack = args.getFirst() == sp;
                final var old = isStack ? in.stack : in.frame;
                Optional<Offset> value = Optional.empty();
                if (op == MOV && args.getLast() == sp)
                    value = in.stack;
                else if (op == MOV && args.getLast() == bp)
                    value = in.frame;
                else if (op == LEA && args.getLast() instanceof AsmMemory m)
                    value = address(in, m);
                else if ((op == ADD || op == SUB) && args.getLast() instanceof AsmImmediate i)
                    value = shift(old, op == ADD ? i.value() : -i.value());
                else if (op == INC || op == DEC)
                    value = shift(old, op == INC ? 1 : -1);
                if (writes.contains(isStack ? sp : bp)) {
                    if (isStack)
                        stack = value;
                    else
                        frame = value;
                }
            }
            return new State(stack, frame);
        }

        private Optional<Slot> explicitSlot(final AsmControlFlow.Site site, final State in, final State out) {
            final var node = site.node();
            final var op = node.opcode();
            if (op == LEA)
                return Optional.empty();
            for (final var operand : node.operands())
                if (operand instanceof AsmMemory m) {
                    final var state = op == POP ? new State(out.stack, in.frame) : in;
                    return address(state, m).map(o -> new Slot(o, m.size().bytes(), sp.size().bits()));
                }
            return Optional.empty();
        }

        private int implicitDelta(final AsmOpcode op) {
            return switch (op) {
                case PUSHA -> -16;
                case POPA -> 16;
                case PUSHF -> -sp.size().bytes();
                case POPF -> sp.size().bytes();
                case PUSHFD -> -4;
                case POPFD -> 4;
                case PUSHFQ -> -8;
                case POPFQ -> 8;
                default -> 0;
            };
        }

        private Optional<Slot> implicitSlot(final AsmControlFlow.Site site, final State in, final State out) {
            final var node = site.node();
            final var op = node.opcode();
            final int delta = implicitDelta(op);
            if (delta != 0)
                return (delta < 0 ? out.stack : in.stack).map(o -> new Slot(o, Math.abs(delta), sp.size().bits()));
            if (op != PUSH && op != POP && op != RET && op != CALL)
                return Optional.empty();
            final int bytes = switch (node.operands().isEmpty() ? null : node.operands().getFirst()) {
                case AsmRegister r -> r.size().bytes();
                case AsmMemory m -> m.size().bytes();
                case null, default -> sp.size().bytes();
            };
            final var base = op == PUSH ? out.stack : op == CALL ? shift(in.stack, -bytes) : in.stack;
            return base.map(o -> new Slot(o, bytes, sp.size().bits()));
        }
    }

    public static AsmStackAnalysis analyze(final AsmControlFlow graph) {
        return analyze(graph, Set.of());
    }

    static AsmStackAnalysis analyze(final AsmControlFlow graph, final Set<Integer> balancedCalls) {
        final var model = switch (graph.program().target().mode()) {
            case BITS16 -> new Model(SP, BP);
            case BITS32 -> new Model(ESP, EBP);
            case BITS64 -> new Model(RSP, RBP);
        };
        final var facts = AsmForward.solve(graph,
                i -> new State(Optional.of(new Offset(i, 0)), Optional.empty()), State::join,
                (i, state) -> balancedCalls.contains(i) ? new State(state.stack(), Optional.empty())
                        : model.transfer(graph.sites().get(i), state));
        final var slots = new HashMap<Integer, Slot>();
        final var implicit = new HashMap<Integer, Slot>();
        facts.before().forEach((i, state) -> {
            final var site = graph.sites().get(i);
            final var out = facts.after().get(i);
            model.explicitSlot(site, state, out).ifPresent(slot -> slots.put(i, slot));
            model.implicitSlot(site, state, out).ifPresent(slot -> implicit.put(i, slot));
        });
        return new AsmStackAnalysis(facts.before(), facts.after(), Map.copyOf(slots), Map.copyOf(implicit));
    }
}

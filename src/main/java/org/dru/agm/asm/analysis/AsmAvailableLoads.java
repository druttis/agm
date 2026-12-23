package org.dru.agm.asm.analysis;

import org.dru.agm.asm.analysis.AsmStackAnalysis.Slot;
import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.module.AsmBinding;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.verification.AsmFunctionVerifier.Contracts;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

/** Successful MOV loads still held by the same register on every incoming path.
 * Requires private, stable, nonvolatile stack storage with unchanged permissions. */
public record AsmAvailableLoads(Map<Integer, Map<AsmRegister, Slot>> before, Set<Integer> redundant) {
    public static AsmAvailableLoads analyze(final AsmControlFlow graph, final Contracts contracts) {
        final var calls = summaries(graph, contracts);
        final var stack = AsmStackAnalysis.analyze(graph, calls.keySet());
        final var loads = new HashMap<Integer, AsmRegister>();
        final var mode = graph.program().target().mode();
        stack.slots().forEach((i, slot) -> {
            final var node = graph.sites().get(i).node();
            final var args = node.operands();
            if (node.opcode() == MOV && args.getFirst() instanceof AsmRegister dst && !dst.overlaps(SP)
                    && args.getLast() instanceof AsmMemory m && (m.base() == RSP || m.base() == ESP)
                    && m.base().size().bits() == mode.defaultAddressSize().bits())
                loads.put(i, dst);
        });
        final var facts = AsmForward.solve(graph, ignored -> Map.<AsmRegister, Slot>of(), AsmAvailableLoads::join,
                (i, in) -> {
                    final var site = graph.sites().get(i);
                    final var effects = site.effects();
                    final var out = new HashMap<>(in);
                    final boolean call = effects.flow() == AsmEffects.Flow.CALL;
                    if (call && !calls.containsKey(i)) return Map.<AsmRegister, Slot>of();
                    final var writes = call ? calls.get(i) : effects.writes();
                    for (final var write : writes) out.keySet().removeIf(write::overlaps);
                    if (effects.writesMemory()) {
                        final var store = switch (site.node().opcode()) {
                            case CALL, PUSH -> stack.implicitSlots().get(i);
                            case MOV -> stack.slots().get(i);
                            default -> null;
                        };
                        if (store == null) out.clear();
                        else out.values().removeIf(slot -> slot.compare(store) != AsmMemoryAlias.DISJOINT);
                    }
                    if (loads.containsKey(i)) out.put(loads.get(i), stack.slots().get(i));
                    return Map.copyOf(out);
                });
        final var redundant = new HashSet<Integer>();
        loads.forEach((i, dst) -> {
            final var old = facts.before().get(i).get(dst);
            if (old != null && old.compare(stack.slots().get(i)) == AsmMemoryAlias.SAME) redundant.add(i);
        });
        return new AsmAvailableLoads(facts.before(), Set.copyOf(redundant));
    }

    private static Map<AsmRegister, Slot> join(final Map<AsmRegister, Slot> first,
                                                final Map<AsmRegister, Slot> second) {
        final var common = new HashMap<>(first);
        common.entrySet().retainAll(second.entrySet());
        return Map.copyOf(common);
    }

    /** Only explicit register-only external summaries. CALL itself still writes the return slot. */
    private static Map<Integer, Set<AsmRegister>> summaries(final AsmControlFlow graph, final Contracts contracts) {
        final var calls = new HashMap<Integer, Set<AsmRegister>>();
        final var target = graph.program().target();
        for (int i = 0; i < graph.sites().size(); i++) {
            final var node = graph.sites().get(i).node();
            if (node.opcode() != CALL || !(node.operands().getFirst() instanceof AsmSymbolReference ref)
                    || ref.addend() != 0 || ref.symbol().binding() != AsmBinding.EXTERN) continue;
            final var summary = contracts.external().get(ref.symbol());
            if (summary == null || !summary.target().equals(target)) continue;
            final var writes = EnumSet.noneOf(AsmRegister.class);
            boolean valid = true;
            for (final var step : summary.code()) {
                final var e = AsmEffects.analyze(step, target);
                if (e.readsMemory() || e.writesMemory() || e.writes().stream().anyMatch(SP::overlaps)) {
                    valid = false;
                    break;
                }
                writes.addAll(e.writes());
            }
            if (valid) calls.put(i, writes);
        }
        return calls;
    }
}

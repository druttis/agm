package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.operand.AsmVirtualRegister;
import org.dru.agm.asm.x86.AsmRegister;

import java.util.*;
import java.util.function.Function;

/** Greedy saturation ordering with preferences for non-interfering copies. */
final class AsmInterferenceGraph {
    private final Map<AsmVirtualRegister, Set<AsmVirtualRegister>> edges = new LinkedHashMap<>();
    private final Map<AsmVirtualRegister, Set<AsmVirtualRegister>> copies = new HashMap<>();

    AsmInterferenceGraph(final Map<AsmVirtualRegister, BitSet> ranges, final List<AsmInstructionNode> nodes) {
        for (final var v : ranges.keySet()) {
            final var neighbors = new LinkedHashSet<AsmVirtualRegister>();
            copies.put(v, new LinkedHashSet<>());
            for (final var other : edges.keySet()) {
                if (v.family() != other.family() || !ranges.get(v).intersects(ranges.get(other)))
                    continue;
                final var overlap = (BitSet) ranges.get(v).clone();
                overlap.and(ranges.get(other));
                final var node = nodes.get(overlap.nextSetBit(0));
                if (overlap.cardinality() == 1 && node.opcode() == AsmOpcode.MOV
                        && node.operands().contains(v) && node.operands().contains(other)) {
                    copies.get(v).add(other);
                    copies.get(other).add(v);
                } else {
                    neighbors.add(other);
                    edges.get(other).add(v);
                }
            }
            edges.put(v, neighbors);
        }
    }

    Map<AsmVirtualRegister, AsmRegister> color(final Function<AsmVirtualRegister, List<AsmRegister>> palette) {
        final var result = new HashMap<AsmVirtualRegister, AsmRegister>();
        final var blocked = new LinkedHashMap<AsmVirtualRegister, Set<Integer>>();
        edges.keySet().forEach(v -> blocked.put(v, new HashSet<>()));
        while (!blocked.isEmpty()) {
            final var v = Collections.max(blocked.keySet(), Comparator
                    .comparingInt((AsmVirtualRegister r) -> blocked.get(r).size())
                    .thenComparingInt(r -> edges.get(r).size()));
            final var unavailable = blocked.remove(v);
            final var choices = new ArrayList<>(palette.apply(v));
            final var preferred = new HashSet<AsmRegister>();
            copies.get(v).forEach(r -> preferred.add(result.get(r)));
            choices.sort(Comparator.comparing(r -> !preferred.contains(r)));
            for (final var r : choices) {
                if (unavailable.contains(r.index()))
                    continue;
                result.put(v, r);
                for (final var neighbor : edges.get(v))
                    if (blocked.containsKey(neighbor))
                        blocked.get(neighbor).add(r.index());
                break;
            }
        }
        return result;
    }
}

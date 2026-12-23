package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Bounded list scheduling. Barriers and control-flow boundaries drain the model. */
public final class AsmScheduler extends AsmInstructionPass {
    private final Map<Integer, AsmInstructionNode> replacements = new HashMap<>();
    private final AsmProcessor cpu;
    private final long cycles;

    private AsmScheduler(final AsmProgramNode program, final AsmProcessor cpu, final boolean reorder) {
        super(program);
        this.cpu = cpu;
        final var weights = new long[graph.sites().size()];
        Arrays.fill(weights, 1);
        final var induction = AsmInduction.analyze(graph);
        final var definitions = induction.isEmpty() ? Map.<Integer, AsmReachingDefinitions.State>of()
                : AsmReachingDefinitions.analyze(graph).before();
        for (final var iv : induction) {
            if (iv.header() == 0 || iv.step() != -1 || iv.update() + 1 >= weights.length)
                continue;
            final var inputs = new HashSet<>(definitions.get(iv.header()).register(iv.register()));
            inputs.remove(iv.update());
            if (inputs.size() != 1 || inputs.contains(AsmReachingDefinitions.ENTRY))
                continue;
            final var init = graph.sites().get(inputs.iterator().next()).node();
            final var jump = graph.sites().get(iv.update() + 1);
            if (init.opcode() == MOV && init.operands().getFirst() == iv.register()
                    && init.operands().getLast() instanceof AsmImmediate k && k.value() > 0
                    && (jump.node().opcode() == JNZ || jump.node().opcode() == JNE)
                    && Objects.equals(jump.target(), iv.header()))
                Arrays.fill(weights, iv.header(), iv.update() + 2, Math.min(k.value(), 1_000_000));
        }
        long total = 0;
        for (final var block : graph.blocks()) {
            for (int i = block.first(); i < block.endExclusive();) {
                final var site = graph.sites().get(i);
                if (!movable(site)) {
                    total += weights[i++] * cpu.timing(site).latency();
                    continue;
                }
                int end = i + 1;
                while (end < block.endExclusive() && end - i < 32 && graph.sites().get(end - 1).adjacentNext()
                        && movable(graph.sites().get(end)))
                    end++;
                total += weights[i] * schedule(i, end - i, reorder);
                i = end;
            }
        }
        cycles = total;
    }

    public static long estimate(final AsmProgramNode program, final AsmProcessor cpu) {
        return new AsmScheduler(program, cpu, false).cycles;
    }

    public static AsmProgramNode schedule(final AsmProgramNode program, final AsmProcessor cpu) {
        if (org.dru.agm.asm.analysis.AsmControlFlow.build(program).layoutSensitive()) return program;
        return new AsmScheduler(program, cpu, true).run();
    }

    private static boolean movable(final AsmControlFlow.Site site) {
        final var e = site.effects();
        if (e.mayTrap() || e.readsMemory() || e.writesMemory() || e.flow() != AsmEffects.Flow.NEXT)
            return false;
        return switch (site.node().opcode()) {
            case MOV, MOVZX, MOVSX, MOVSXD, ADD, SUB, AND, OR, XOR, IMUL, INC, DEC, NEG, NOT, CMP, TEST ->
                    site.node().operands().stream().allMatch(a -> a instanceof AsmImmediate
                            || a instanceof AsmRegister r && !r.overlaps(AsmRegister.SP));
            default -> false;
        };
    }

    private static boolean conflict(final AsmEffects x, final AsmEffects y) {
        for (final var r : x.writes())
            if (y.reads().stream().anyMatch(r::overlaps) || y.writes().stream().anyMatch(r::overlaps))
                return true;
        for (final var r : y.writes())
            if (x.reads().stream().anyMatch(r::overlaps))
                return true;
        return (!x.flagsWritten().isEmpty() || !x.flagsUndefined().isEmpty())
                && (!y.flagsWritten().isEmpty() || !y.flagsUndefined().isEmpty());
    }

    private int schedule(final int start, final int n, final boolean reorder) {
        final var sites = graph.sites().subList(start, start + n);
        final var cost = sites.stream().map(cpu::timing).toList();
        final var lanes = new EnumMap<AsmProcessor.Unit, int[]>(AsmProcessor.Unit.class);
        final int[] predecessors = new int[n], data = new int[n], priority = new int[n], finish = new int[n];
        for (int i = n - 1; i >= 0; i--) {
            final var t = cost.get(i);
            lanes.putIfAbsent(t.unit(), new int[t.lanes()]);
            for (int j = i + 1; j < n; j++)
                if (conflict(sites.get(i).effects(), sites.get(j).effects())) {
                    predecessors[j] |= 1 << i;
                    // Output and anti-dependencies constrain order, not result availability.
                    for (final var r : sites.get(i).effects().writes())
                        if (sites.get(j).effects().reads().stream().anyMatch(r::overlaps)) {
                            data[j] |= 1 << i;
                            priority[i] = Math.max(priority[i], priority[j]);
                        }
                }
            priority[i] += t.latency();
        }
        int issued = 0, cycle = 0, used = 0, duration = 0;
        for (int slot = 0; slot < n; slot++) {
            int best = -1, earliest = Integer.MAX_VALUE, lane = 0;
            for (int i = 0; i < n; i++) {
                if ((issued & (1 << i)) != 0 || (predecessors[i] & ~issued) != 0)
                    continue;
                int ready = cycle;
                for (int deps = data[i]; deps != 0; deps &= deps - 1)
                    ready = Math.max(ready, finish[Integer.numberOfTrailingZeros(deps)]);
                final var available = lanes.get(cost.get(i).unit());
                int unit = 0;
                for (int j = 1; j < available.length; j++)
                    if (available[j] < available[unit])
                        unit = j;
                ready = Math.max(ready, available[unit]);
                if (ready < earliest || ready == earliest && priority[i] > priority[best]) {
                    best = i;
                    earliest = ready;
                    lane = unit;
                }
                if (!reorder)
                    break;
            }
            if (earliest > cycle) {
                cycle = earliest;
                used = 0;
            }
            final var t = cost.get(best);
            lanes.get(t.unit())[lane] = cycle + t.interval();
            finish[best] = cycle + t.latency();
            duration = Math.max(duration, finish[best]);
            issued |= 1 << best;
            if (slot != best)
                replacements.put(start + slot, sites.get(best).node());
            if (++used == cpu.width()) {
                cycle++;
                used = 0;
            }
        }
        return duration;
    }

    @Override
    AsmInstructionNode replace(final int position, final AsmInstructionNode node) {
        return replacements.getOrDefault(position, node);
    }
}

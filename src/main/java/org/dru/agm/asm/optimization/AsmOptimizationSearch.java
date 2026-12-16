package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.*;

import java.util.*;

/** Strict improvement, bounded rounds and per-search assembly cache. */
public record AsmOptimizationSearch(AsmProgramNode program, Cost original, Cost selected,
                                    int evaluated, int rounds) {
    public record Cost(long bytes, long cycles) {
        public double score(final AsmOptimizationGoal goal) {
            return goal.score(bytes, cycles);
        }
    }

    private static Cost cost(final AsmProgramNode p, final AsmProcessor cpu, final AsmNasmFormat format,
                             final Map<String, Cost> cache) {
        return cache.computeIfAbsent(AsmNasmWriterVisitor.generate(p, format), ignored ->
                new Cost(AsmInstructionSize.measure(p, format).bytes(), AsmScheduler.estimate(p, cpu)));
    }

    public static AsmOptimizationSearch search(final AsmProgramNode program, final AsmOptimizationGoal goal,
                                                final AsmProcessor cpu, final AsmNasmFormat format,
                                                final int maxRounds) {
        if (maxRounds < 1)
            throw new IllegalArgumentException("Expected a positive round limit");
        final var cache = new HashMap<String, Cost>();
        final var original = cost(program, cpu, format, cache);
        var best = original;
        var current = program;
        int rounds = 0;
        while (rounds < maxRounds) {
            rounds++;
            final var start = current;
            final var local = AsmOptimizer.optimize(start);
            final var loops = AsmOptimizer.optimizeLoops(start);
            final var candidates = new LinkedHashSet<>(List.of(local, loops, AsmScheduler.schedule(start, cpu)));
            if (loops != start)
                candidates.add(AsmOptimizer.optimize(loops));
            for (final var candidate : candidates) {
                if (candidate == start)
                    continue;
                final var value = cost(candidate, cpu, format, cache);
                if (value.score(goal) < best.score(goal)
                        || value.score(goal) == best.score(goal) && value.bytes() < best.bytes()) {
                    current = candidate;
                    best = value;
                }
            }
            if (current == start)
                break;
        }
        return new AsmOptimizationSearch(current, original, best, cache.size(), rounds);
    }
}

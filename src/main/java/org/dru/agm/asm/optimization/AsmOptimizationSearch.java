package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.verification.*;

import java.util.*;

/** Strict improvement, bounded rounds and per-search assembly cache. */
public record AsmOptimizationSearch(AsmProgramNode program, Cost original, Cost selected,
                                    int evaluated, int rounds) {
    public record Cost(long bytes, long cycles) {
        public double score(final AsmOptimizationGoal goal) {
            return goal.score(bytes, cycles);
        }

        public boolean betterThan(final Cost other, final AsmOptimizationGoal goal) {
            return score(goal) < other.score(goal) || score(goal) == other.score(goal) && bytes < other.bytes;
        }

        public static Cost measure(final AsmProgramNode p, final AsmProcessor cpu, final AsmNasmFormat format) {
            return new Cost(AsmInstructionSize.measure(p, format).bytes(), AsmScheduler.estimate(p, cpu));
        }
    }

    public record Trial(int round, String pass, AsmProgramNode before, AsmProgramNode candidate,
                        Cost cost, AsmVerification verification, boolean accepted) {
        static Trial evaluate(final int round, final String pass, final AsmProgramNode before,
                              final AsmProgramNode candidate, final Cost cost, final Cost best,
                              final AsmOptimizationGoal goal, final AsmFlow.Limits limits) {
            final var proof = AsmVerification.check(before, candidate, limits);
            return new Trial(round, pass, before, candidate, cost, proof,
                    proof.verdict() == AsmVerification.Verdict.PROVED && cost.betterThan(best, goal));
        }

        public AsmRegression regression(final long seed) {
            return new AsmRegression(pass, seed, verification.limits(), verification.counterexample().orElseThrow(),
                    before, candidate);
        }
    }

    public record Verified(AsmOptimizationSearch search, AsmOptimizationGoal goal, AsmProcessor cpu,
                           AsmNasmFormat format, int maxRounds, AsmFlow.Limits limits, List<Trial> trials) {
        public Verified {
            trials = List.copyOf(trials);
        }

        public String summary() {
            final var text = new StringJoiner(System.lineSeparator());
            text.add(goal + " " + cpu + " " + format + " rounds=" + search.rounds + "/" + maxRounds
                    + " limits=" + limits + " original=" + search.original + " selected=" + search.selected);
            for (final var trial : trials)
                text.add("round=" + trial.round + " pass=" + trial.pass + " cost=" + trial.cost
                        + " accepted=" + trial.accepted + " " + trial.verification.summary());
            return text.toString();
        }
    }

    private static Cost cost(final AsmProgramNode p, final AsmProcessor cpu, final AsmNasmFormat format,
                             final Map<String, Cost> cache) {
        return cache.computeIfAbsent(AsmNasmWriterVisitor.generate(p, format), ignored ->
                Cost.measure(p, cpu, format));
    }

    public static AsmOptimizationSearch search(final AsmProgramNode program, final AsmOptimizationGoal goal,
                                                final AsmProcessor cpu, final AsmNasmFormat format,
                                                final int maxRounds) {
        return run(program, goal, cpu, format, maxRounds, null, null);
    }

    public static Verified searchVerified(final AsmProgramNode program, final AsmOptimizationGoal goal,
                                          final AsmProcessor cpu, final AsmNasmFormat format,
                                          final int maxRounds, final AsmFlow.Limits limits) {
        final var trials = new ArrayList<Trial>();
        final var search = run(program, goal, cpu, format, maxRounds, Objects.requireNonNull(limits), trials);
        return new Verified(search, goal, cpu, format, maxRounds, limits, trials);
    }

    private static AsmOptimizationSearch run(final AsmProgramNode program, final AsmOptimizationGoal goal,
                                              final AsmProcessor cpu, final AsmNasmFormat format,
                                              final int maxRounds, final AsmFlow.Limits limits,
                                              final List<Trial> trials) {
        goal.requireObjectGoal();
        if (maxRounds < 1)
            throw new IllegalArgumentException("Expected a positive round limit");
        final var cache = new HashMap<String, Cost>();
        final var original = cost(program, cpu, format, cache);
        if (org.dru.agm.asm.analysis.AsmControlFlow.build(program).layoutSensitive())
            return new AsmOptimizationSearch(program, original, original, cache.size(), 0);
        var best = original;
        var current = program;
        int rounds = 0;
        while (rounds < maxRounds) {
            rounds++;
            final var start = current;
            final var local = AsmOptimizer.optimize(start);
            final var loops = AsmOptimizer.optimizeLoops(start);
            final var candidates = new LinkedHashMap<AsmProgramNode, String>();
            candidates.put(local, "optimize");
            candidates.putIfAbsent(loops, "optimizeLoops");
            candidates.putIfAbsent(AsmScheduler.schedule(start, cpu), "schedule");
            if (loops != start)
                candidates.putIfAbsent(AsmOptimizer.optimize(loops), "optimizeLoops+optimize");
            for (final var candidate : candidates.keySet()) {
                if (candidate == start)
                    continue;
                final var value = cost(candidate, cpu, format, cache);
                final boolean accept;
                if (trials == null) {
                    accept = value.betterThan(best, goal);
                } else {
                    final var trial = Trial.evaluate(rounds, candidates.get(candidate), start, candidate,
                            value, best, goal, limits);
                    trials.add(trial);
                    accept = trial.accepted();
                }
                if (accept) {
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

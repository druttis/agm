package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.module.AsmSymbol;
import org.dru.agm.asm.optimization.AsmLinkedSize.*;
import org.dru.agm.asm.verification.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.optimization.AsmOptimizationGoal.*;

/** Rank COFF candidates without execution. Only use search with trusted fixtures as it runs both executables. */
public record AsmCompressedSize(AsmOptimizationGoal goal, AsmLinkedSize linked, List<Estimate> ranking,
                                long elapsedNanos, int maxRuns) {
    public record Estimate(String path, long bytes, double bits, boolean reversedObjects) {
        public String source() {
            return reversedObjects ? path.substring(0, path.lastIndexOf('/')) : path;
        }
    }

    public enum Rules { ALL, LIFETIME, SCHEDULE, CODE, DATA, SECTIONS, COMBINED }

    /** Movable symbols and order-independent object inputs require explicit caller guarantees. */
    public record Options(int candidates, int maxRuns, Set<AsmSymbol> additional, Optional<AsmAbi> privateFrames,
                          Set<AsmSymbol> movable, boolean reorderObjects, Rules rules) {
        public Options {
            if (candidates < 1 || maxRuns < 1) throw new IllegalArgumentException("Expected positive budgets");
            additional = Set.copyOf(additional);
            movable = Set.copyOf(movable);
            Objects.requireNonNull(privateFrames);
            Objects.requireNonNull(rules);
        }

        public Options(final int candidates, final int maxRuns, final Set<AsmSymbol> additional,
                       final Optional<AsmAbi> privateFrames, final Set<AsmSymbol> movable, final boolean reorderObjects) {
            this(candidates, maxRuns, additional, privateFrames, movable, reorderObjects, Rules.ALL);
        }

        public Options(final int candidates, final int maxRuns) {
            this(candidates, maxRuns, Set.of(), Optional.empty(), Set.of(), false);
        }
    }

    public AsmCompressedSize {
        ranking = List.copyOf(ranking);
    }

    public int runs() {
        return linked.measurements().stream().mapToInt(m -> m.runs().size()).sum();
    }

    public String summary() {
        final var lines = new StringJoiner("\n");
        lines.add(goal + " selected=" + linked.selected() + " ns=" + elapsedNanos + " builds=" + runs()
                + "/" + maxRuns + " candidates=" + linked.objectSearch().trials().size()
                + "/" + linked.objectSearch().budget());
        final var byPath = new HashMap<String, Estimate>();
        for (final var e : ranking) byPath.put(e.path(), e);
        final var proofs = new HashMap<String, String>();
        proofs.put("original", "reference");
        for (final var trial : linked.objectSearch().trials())
            proofs.put(trial.path(), trial.verification().toString());
        for (final var trial : linked.objectSearch().trials())
            if (trial.verification().result() != AsmSymbolic.Result.EQUIVALENT)
                lines.add("Rejected " + trial.path() + " " + trial.verification());
        if (linked.objectSearch().trials().isEmpty()) lines.add(linked.objectSearch().reason());
        for (final var m : linked.measurements()) {
            final var estimate = byPath.get(m.path());
            final var stats = m.sizes();
            final String range = stats.getCount() == 0 ? "unavailable" : stats.getMin() == stats.getMax()
                    ? Long.toString(stats.getMin()) : stats.getMin() + ".." + stats.getMax();
            lines.add(String.format(Locale.ROOT, "%s bits=%.2f object=%d packed=%s proof=%s status=%s",
                    m.path(), estimate.bits(), m.objectBytes(), range, proofs.get(estimate.source()),
                    m.runs().stream().map(r -> r.status() + " " + r.detail()).distinct().toList()));
        }
        return lines.toString();
    }

    /** Fraction of correctly ordered measured pairs. Excludes ties and changes of linker order. */
    public OptionalDouble agreement() {
        final var measured = new HashMap<String, Long>();
        for (final var m : linked.measurements())
            if (m.accepted()) measured.put(m.path(), m.sizes().getMax());
        final var rows = ranking.stream().filter(e -> !e.reversedObjects() && measured.containsKey(e.path())).toList();
        long pairs = 0, correct = 0;
        for (int i = 0; i < rows.size(); i++)
            for (int j = i + 1; j < rows.size(); j++) {
                final var a = rows.get(i);
                final var b = rows.get(j);
                final int actual = Long.compare(measured.get(a.path()), measured.get(b.path()));
                if (actual == 0 || a.bits() == b.bits()) continue;
                pairs++;
                if (Double.compare(a.bits(), b.bits()) == actual) correct++;
            }
        return pairs == 0 ? OptionalDouble.empty() : OptionalDouble.of((double) correct / pairs);
    }

    private static List<String> swapInputs(final List<String> command) {
        final var copy = new ArrayList<>(command);
        final int index = copy.indexOf("code.obj");
        if (index < 2 || !copy.get(index - 1).toLowerCase(Locale.ROOT).endsWith(".obj"))
            throw new IllegalArgumentException("Expected startup object followed by code.obj");
        Collections.swap(copy, index, index - 1);
        return copy;
    }

    /** Verified candidates plus the reference, without linking or executing any program. */
    public record Ranking(AsmGlobalSize search, Map<String, AsmProgramNode> programs, List<Estimate> estimates) {
        public Ranking {
            programs = Map.copyOf(programs);
            estimates = List.copyOf(estimates);
        }
    }

    public static Ranking rank(final AsmProgramNode original, final AsmNasmFormat format,
                               final AsmOptimizationGoal goal, final Options options) {
        if (format == AsmNasmFormat.BIN || goal != COMPRESSED_SIZE && goal != SIZE)
            throw new IllegalArgumentException("Expected COFF and SIZE or COMPRESSED_SIZE");
        final var programs = new LinkedHashMap<String, AsmProgramNode>();
        programs.put("original", original);
        final var layout = goal == COMPRESSED_SIZE
                ? Optional.of(new AsmMovableData(original, options.movable(), options.rules())) : Optional.<AsmMovableData>empty();
        final var costs = new HashMap<String, Estimate>();
        final var search = AsmGlobalSize.search(original, format, options.candidates(), options.additional(),
                options.privateFrames(), programs::put, layout, (path, program) -> {
                    final var measured = AsmInstructionSize.modeled(program, format);
                    costs.put(path, new Estimate(path, measured.payload().bytes(), measured.bits(), false));
                    return measured.payload();
                });
        final boolean reorder = goal == COMPRESSED_SIZE && options.rules() == Rules.ALL && options.reorderObjects()
                && AsmModuleCheck.restriction(original).isEmpty();
        final var ranked = new ArrayList<Estimate>();
        for (final var path : programs.keySet()) {
            final var estimate = costs.get(path);
            ranked.add(estimate);
            if (reorder) ranked.add(new Estimate(path + "/reordered", estimate.bytes(), estimate.bits(), true));
        }
        // Always run the baseline first, independent of its model score.
        ranked.subList(1, ranked.size()).sort(goal == SIZE ? Comparator.comparingLong(Estimate::bytes)
                : Comparator.comparingDouble(Estimate::bits).thenComparing(Estimate::reversedObjects));
        return new Ranking(search, programs, ranked);
    }

    public static AsmCompressedSize search(final AsmProgramNode original, final AsmNasmFormat format,
                                           final AsmOptimizationGoal goal, final Options options,
                                           final Tools tools, final Path output, final int expectedExit)
            throws IOException, InterruptedException {
        if (options.maxRuns() < tools.repetitions())
            throw new IllegalArgumentException("Budget must include all reference repetitions");
        final long start = System.nanoTime();
        final var ranking = rank(original, format, goal, options);
        final var search = ranking.search();
        final var programs = ranking.programs();
        final var ranked = ranking.estimates();
        final var reversed = ranked.stream().anyMatch(Estimate::reversedObjects)
                ? new Tools(swapInputs(tools.plain()), swapInputs(tools.packed()),
                tools.repetitions(), tools.timeoutSeconds()) : tools;
        Files.createDirectories(output);
        final var measurements = new ArrayList<Measurement>();
        Measurement best = null;
        var selected = original;
        for (final var estimate : ranked) {
            if (measurements.size() >= options.maxRuns() / tools.repetitions()) break;
            final var path = estimate.path();
            final var program = programs.get(estimate.source());
            final var m = AsmLinkedSize.measure(path, program, estimate.bytes(), format,
                    estimate.reversedObjects() ? reversed : tools, output, expectedExit);
            measurements.add(m);
            if (!m.accepted()) {
                if (best == null) break;
                continue;
            }
            if (best == null || (goal == SIZE ? m.objectBytes() < best.objectBytes()
                    : m.sizes().getMax() < best.sizes().getMin())) {
                best = m;
                selected = program;
            }
        }
        final var executable = Optional.ofNullable(best).flatMap(m -> m.runs().stream()
                .min(Comparator.comparingLong(Run::packedBytes))).map(r -> r.directory().resolve("packed.exe"));
        final var result = new AsmLinkedSize(selected, best == null ? "original" : best.path(), executable,
                search, measurements);
        return new AsmCompressedSize(goal, result, ranked, System.nanoTime() - start, options.maxRuns());
    }
}

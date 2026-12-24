package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.module.AsmSymbol;
import org.dru.agm.asm.optimization.AsmCompressedSize.Rules;
import org.dru.agm.asm.optimization.AsmLinkedSize.*;
import org.dru.agm.asm.verification.*;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Opt-in search on trusted programs only. Both plain and packed executables are run. */
public final class AsmAnnealing {
    private AsmAnnealing() {}

    public enum Strategy { SWEEP, ANNEAL }
    public enum Stop { CANDIDATES, LINKS, TIME, CANCELLED, REFERENCE_FAILED, RESTRICTED, COMPLETE }

    public record Budget(long seed, int candidates, int links, Duration time) {
        public Budget {
            if (candidates < 0 || links < 1 || time.toNanos() < 0)
                throw new IllegalArgumentException("Invalid search budget");
        }
    }

    public record Result(AsmProgramNode program, Set<Rules> selected, Optional<Measurement> reference,
                         Optional<Measurement> best, Path directory,
                         Stop stop, int proposals, int links, int hits, long nanos, List<String> trace) {
        public Result {
            selected = Set.copyOf(selected);
            trace = List.copyOf(trace);
        }

        public String summary() {
            return trace.getFirst() + " stop=" + stop + " proposals=" + proposals + " links=" + links
                    + " hits=" + hits + " ns=" + nanos + " reference=" + reference.map(m -> m.sizes().getMin()).orElse(-1L)
                    + " best=" + best.map(Measurement::path).orElse("none")
                    + " packed=" + best.map(m -> m.sizes().getMax()).orElse(-1L);
        }
    }

    private static final List<Rules> RULES = List.of(Rules.LIFETIME, Rules.SCHEDULE, Rules.CODE,
            Rules.DATA, Rules.SECTIONS);

    private record Trial(AsmProgramNode program, Set<Rules> rules, Measurement measurement) {}

    private static final class Search {
        final long start = System.nanoTime();
        final Budget budget;
        final BooleanSupplier cancelled;
        final List<String> trace = new ArrayList<>();
        final Map<String, Measurement> cache = new HashMap<>();
        int proposals, links, hits;
        Measurement reference;
        Trial best;

        Search(final Strategy strategy, final Budget budget, final BooleanSupplier cancelled) {
            this.budget = budget;
            this.cancelled = cancelled;
            trace.add(strategy + " " + budget);
        }

        Stop interruption() {
            if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) return Stop.CANCELLED;
            return System.nanoTime() - start >= budget.time().toNanos() ? Stop.TIME : null;
        }

        Stop run(final AsmProgramNode original, final AsmNasmFormat format, final Set<AsmSymbol> movable,
                 final Strategy strategy, final Tools tools, final Path output, final int expected)
                throws IOException {
            final var layout = new AsmMovableData(original, movable);
            final var random = new Random(budget.seed());
            final var current = EnumSet.noneOf(Rules.class);
            long score = 0;
            while (true) {
                final var stop = interruption();
                if (stop != null) return stop;
                final var choice = current.clone();
                if (best != null) {
                    if (proposals >= budget.candidates()) return Stop.CANDIDATES;
                    if (links > budget.links() - tools.repetitions()) return Stop.LINKS;
                    if (strategy == Strategy.SWEEP) {
                        if (proposals > RULES.size()) return Stop.COMPLETE;
                        if (proposals == RULES.size()) choice.addAll(RULES);
                        else choice.add(RULES.get(proposals));
                    } else {
                        final var toggle = RULES.get(random.nextInt(RULES.size()));
                        if (!choice.add(toggle)) choice.remove(toggle);
                    }
                    proposals++;
                }
                final String path = choice.isEmpty() ? "original" : choice.toString();
                final AsmProgramNode program;
                final String source;
                try {
                    program = layout.combine(original, choice);
                    source = AsmNasmWriterVisitor.generate(program, format);
                    if (best != null && !cache.containsKey(source)) {
                        final var proof = AsmModuleCheck.compare(original, layout.canonical(program), Set.of(), Optional.empty());
                        trace.add(path + " " + proof);
                        if (proof.result() != AsmSymbolic.Result.EQUIVALENT) continue;
                    }
                } catch (final IllegalArgumentException unsupported) {
                    if (best == null) throw unsupported;
                    trace.add(path + " INCONCLUSIVE " + unsupported.getMessage());
                    continue;
                }
                var measured = cache.get(source);
                if (measured == null) {
                    final var runs = new ArrayList<Run>();
                    for (int i = 0; i < tools.repetitions(); i++) {
                        final var abort = interruption();
                        if (abort != null) return abort;
                        links++;
                        final Run run;
                        try {
                            run = AsmLinkedSize.measureOnce(source, format, tools, output, expected);
                        } catch (final InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return Stop.CANCELLED;
                        }
                        runs.add(run);
                        trace.add(path + " " + run.status() + " bytes=" + run.packedBytes() + " " + run.directory()
                                + " " + run.detail());
                        if (run.status() != Status.MATCH) break;
                    }
                    final long bytes = runs.getFirst().status() == Status.MATCH
                            ? AsmInstructionSize.payload(runs.getFirst().directory().resolve("code.obj"), format) : 0;
                    measured = new Measurement(path, bytes, runs);
                    cache.put(source, measured);
                } else {
                    hits++;
                    trace.add(path + " cached=" + measured.path());
                }
                if (!measured.accepted()) {
                    if (best == null) return Stop.REFERENCE_FAILED;
                    continue;
                }
                final long cost = measured.sizes().getMax();
                if (best == null || cost < best.measurement().sizes().getMin())
                    best = new Trial(program, choice, measured);
                if (proposals == 0) {
                    reference = measured;
                    score = cost;
                    final var reason = AsmModuleCheck.restriction(original);
                    if (reason.isPresent()) {
                        trace.add(reason.get());
                        return Stop.RESTRICTED;
                    }
                } else if (strategy == Strategy.ANNEAL) {
                    // Geometric cooling from two bytes to 0.05 bytes per move.
                    final double temperature = 2 * StrictMath.pow(0.025, (proposals - 1.0) / Math.max(1, budget.candidates() - 1));
                    final boolean accept = cost <= score || random.nextDouble() < StrictMath.exp((score - cost) / temperature);
                    trace.add(path + " accept=" + accept);
                    if (accept) {
                        current.clear();
                        current.addAll(choice);
                        score = cost;
                    }
                }
            }
        }
    }

    public static Result search(final AsmProgramNode original, final AsmNasmFormat format,
                                final Set<AsmSymbol> movable, final Strategy strategy, final Budget budget,
                                final Tools tools, final Path output, final int expected, final BooleanSupplier cancelled)
            throws IOException {
        Objects.requireNonNull(strategy);
        Objects.requireNonNull(cancelled);
        if (format == AsmNasmFormat.BIN || budget.links() < tools.repetitions())
            throw new IllegalArgumentException("Expected COFF and budget for the reference");
        final var search = new Search(strategy, budget, cancelled);
        final var directory = Files.createTempDirectory(Files.createDirectories(output), "agm-search-");
        search.trace.add(format + " expected=" + expected + " movable=" + movable
                + " nasm=" + System.getenv().getOrDefault("NASM_EXE", "nasm") + " tools=" + tools);
        final var stop = search.run(original, format, Set.copyOf(movable), strategy, tools, directory, expected);
        final var best = Optional.ofNullable(search.best);
        final var result = new Result(best.map(Trial::program).orElse(original), best.map(Trial::rules).orElse(Set.of()),
                Optional.ofNullable(search.reference), best.map(Trial::measurement), directory, stop, search.proposals, search.links, search.hits,
                System.nanoTime() - search.start, search.trace);
        Files.writeString(directory.resolve("search.log"), String.join("\n", result.trace()) + "\n" + result.summary() + "\n");
        if (best.isPresent()) Files.writeString(directory.resolve("best.asm"),
                AsmNasmWriterVisitor.generate(result.program(), format));
        return result;
    }
}

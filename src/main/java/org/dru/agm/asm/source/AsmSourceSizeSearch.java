package org.dru.agm.asm.source;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.AsmNasmWriterVisitor;
import org.dru.agm.asm.optimization.AsmLocalSize;
import org.dru.agm.asm.source.AsmSourceOptimizer.*;
import org.dru.agm.asm.verification.AsmVerification.Verdict;

import java.io.IOException;
import java.util.*;

final class AsmSourceSizeSearch {
    private static final int LIMIT = 64;

    private AsmSourceSizeSearch() {}

    static Result run(final AsmFileOptimizer job, final AsmSourceFile source, final AsmNasmParser.Result original,
                      final AsmFileOptimizer.Measurement first, final List<String> details) throws IOException {
        final var graph = AsmControlFlow.build(original.program());
        details.add("Local proofs: relocatable code, symbolic entries, no code inspection, "
                + job.localSize() + ", NASM trial limit " + LIMIT);
        AsmDispatchTables.analyze(graph).sites().forEach((index, table) ->
                details.add("Dispatch " + table.table().name() + " [" + table.first() + ".." + table.last()
                        + "] targets " + table.known().size() + ", unknown=" + table.unknown()));
        final var skipped = new ArrayList<Skip>();
        final var savings = new LinkedHashMap<String, Long>();
        final var origins = new IdentityHashMap<AsmNode, AsmExpansion.Line>(original.origins());
        var parsed = original;
        var file = source;
        var current = first;
        int attempts = 0;
        if (job.output() == Output.EXPANDED) {
            file = AsmSourceOptimizer.render(source, job.options(), job.target(), job.format(),
                    job.output(), original, original.program()).file()
                    .orElseThrow(() -> new IOException("Cannot generate standalone baseline"));
            current = job.measure(file, original.program(), job.options());
            if (current.cost().bytes() != first.cost().bytes())
                throw new IOException("Regeneration changed the baseline size");
        }
        search:
        while (attempts < LIMIT) {
            // Retain diagnostics across rounds, including superseded candidates.
            for (final var trial : AsmLocalSize.analyze(parsed.program(), job.localSize())) {
                final var line = parsed.origins().get(trial.at());
                String reason = trial.rule() + " " + trial.verdict() + " " + trial.reason();
                reason += ", estimated saving " + trial.estimatedSaving() + " bytes";
                if (trial.verdict() == Verdict.PROVED) {
                    final var rendered = AsmSourceOptimizer.render(file, job.options(), job.target(), job.format(),
                            job.output(), parsed, trial.candidate());
                    if (rendered.file().isEmpty() || rendered.file().get() == file) {
                        reason += ", protected or ambiguous source";
                    } else {
                        final var next = rendered.file().get();
                        if (attempts == LIMIT) {
                            skipped.add(new Skip(line.origin(), reason + ", trial budget exhausted", line.trace()));
                            break search;
                        }
                        attempts++;
                        try {
                            final var check = AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(next, job.options()),
                                    job.target());
                            if (!AsmNasmWriterVisitor.generate(check.program(), job.format()).equals(
                                    AsmNasmWriterVisitor.generate(trial.candidate(), job.format())))
                                throw new IllegalArgumentException("Reparse changed candidate");
                            final var measured = job.measure(next, check.program(), job.options());
                            final long delta = current.cost().bytes() - measured.cost().bytes();
                            if (delta > 0) {
                                savings.merge(trial.rule(), delta, Long::sum);
                                details.add(reason + ", saved " + delta + " bytes at " + line.origin());
                                file = next;
                                if (job.output() == Output.EXPANDED) {
                                    // Keep diagnostics anchored to the input, even after earlier edits.
                                    for (final var section : trial.candidate().sections())
                                        for (final var node : section.children())
                                            origins.putIfAbsent(node, line);
                                    parsed = new AsmNasmParser.Result(trial.candidate(), origins);
                                } else parsed = check;
                                current = measured;
                                continue search;
                            }
                            reason += ", no net saving, measured delta " + delta + " bytes";
                        } catch (final IOException | IllegalArgumentException invalid) {
                            if (Thread.currentThread().isInterrupted()) throw new IOException(invalid);
                            reason += ", rejected " + invalid.getMessage();
                        }
                    }
                }
                final var rejection = new Skip(line.origin(), reason, line.trace());
                if (!skipped.contains(rejection)) skipped.add(rejection);
            }
            break;
        }
        if (attempts >= LIMIT) details.add("INCONCLUSIVE search budget exhausted");
        savings.forEach((rule, bytes) -> details.add(rule + " total saved " + bytes + " bytes"));
        return new Result(Optional.of(file), List.of(), skipped);
    }
}

package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.optimization.AsmInstructionSize.Payload;
import org.dru.agm.asm.optimization.AsmOptimizer.Pass;
import org.dru.agm.asm.verification.*;

import java.util.*;
import java.util.function.BiConsumer;

import static org.dru.agm.asm.verification.AsmSymbolic.Result.*;

/** Breadth-first SIZE search. Only verified states enter the frontier, even on plateaus. */
public record AsmGlobalSize(AsmProgramNode program, Payload original, Payload selected, String path,
                            int budget, boolean budgetReached, long elapsedNanos, List<Trial> trials,
                            String reason) {
    public record Trial(String path, Optional<Payload> size, AsmModuleCheck verification) {}
    private record State(AsmProgramNode program, String path) {}

    public AsmGlobalSize {
        trials = List.copyOf(trials);
    }

    public String summary() {
        return "SIZE " + original + " -> " + selected + ", saved=" + (original.bytes() - selected.bytes())
                + ", candidates=" + trials.size() + "/" + budget + ", ns=" + elapsedNanos
                + ", " + path + " " + reason;
    }

    /** With private frames, supply every local ABI entry and allow unobservable internal calls. */
    public static AsmGlobalSize search(final AsmProgramNode original, final AsmNasmFormat format,
                                       final int budget, final Set<AsmSymbol> additional,
                                       final Optional<AsmAbi> privateFrames) {
        return search(original, format, budget, additional, privateFrames, (path, program) -> {});
    }

    static AsmGlobalSize search(final AsmProgramNode original, final AsmNasmFormat format,
                                final int budget, final Set<AsmSymbol> additional,
                                final Optional<AsmAbi> privateFrames,
                                final BiConsumer<String, AsmProgramNode> verified) {
        if (budget < 1) throw new IllegalArgumentException("Expected a positive candidate budget");
        final long start = System.nanoTime();
        final var baseline = AsmInstructionSize.measurePayload(original, format);
        final var trials = new ArrayList<Trial>();
        final var restriction = AsmModuleCheck.restriction(original);
        if (restriction.isPresent())
            return new AsmGlobalSize(original, baseline, baseline, "original", budget, false,
                    System.nanoTime() - start, trials, "INCONCLUSIVE " + restriction.get());
        final var entries = Set.copyOf(additional);
        final var seen = new HashSet<String>();
        seen.add(AsmNasmWriterVisitor.generate(original, format));
        final var queue = new ArrayDeque<State>();
        var best = new State(original, "original");
        var size = baseline;
        String reason = "No smaller verified candidate";
        queue.add(best);
        search:
        while (!queue.isEmpty()) {
            final var parent = queue.remove();
            for (final var pass : passes(parent.program(), entries, privateFrames.isPresent())) {
                final var path = parent.path() + "/" + pass.name();
                Optional<Payload> measured = Optional.empty();
                try {
                    final var next = pass.transform().apply(parent.program());
                    if (next == parent.program() || !seen.add(AsmNasmWriterVisitor.generate(next, format))) continue;
                    final var payload = AsmInstructionSize.measurePayload(next, format);
                    measured = Optional.of(payload);
                    final var check = AsmModuleCheck.compare(original, next, entries, privateFrames);
                    trials.add(new Trial(path, measured, check));
                    if (check.result() == EQUIVALENT) {
                        final var state = new State(next, path);
                        queue.add(state);
                        verified.accept(path, next);
                        if (payload.bytes() < size.bytes()) {
                            best = state;
                            size = payload;
                            reason = check.toString();
                        }
                    }
                } catch (final IllegalArgumentException unsupported) {
                    trials.add(new Trial(path, measured, new AsmModuleCheck(INCONCLUSIVE, unsupported.getMessage())));
                }
                if (trials.size() == budget) break search;
            }
        }
        if (best.program() == original && !trials.isEmpty()) {
            final long proven = trials.stream().filter(t -> t.verification().result() == EQUIVALENT).count();
            reason += ", equivalent=" + proven + ", first check=" + trials.getFirst().verification();
        }
        return new AsmGlobalSize(best.program(), baseline, size, best.path(), budget, trials.size() == budget,
                System.nanoTime() - start, trials, reason);
    }

    private static List<Pass> passes(final AsmProgramNode program, final Set<AsmSymbol> entries,
                                     final boolean privateFrames) {
        final var passes = new ArrayList<Pass>();
        passes.add(new Pass("peephole", AsmPeepholeVisitor::optimize));
        passes.add(new Pass("instructions", p -> AsmInstructionOptimizer.optimize(p, false)));
        passes.add(new Pass("reuse", p -> AsmRedundancyOptimizer.optimize(p, false, AsmFunctionVerifier.Contracts.NONE)));
        passes.add(new Pass("blocks", AsmBranchOptimizer::optimize));
        passes.add(new Pass("jumps", AsmJumpOptimizationVisitor::optimize));
        final var functions = AsmCallGraph.analyze(AsmControlFlow.build(program)).transfers().keySet();
        if (!functions.isEmpty())
            passes.add(new Pass("functions", p -> AsmFunctionOptimizer.optimize(p, privateFrames ? entries : functions)));
        final var section = program.sections().stream()
                .filter(s -> s.section().flags().contains(AsmSectionFlag.EXECUTE)).findFirst().orElseThrow();
        if (section.children().stream().allMatch(AsmFunctionNode.class::isInstance)) {
            for (int i = privateFrames ? 0 : 1; i + 1 < section.children().size(); i++) {
                final int index = i;
                passes.add(new Pass("swap-" + index, p -> {
                    final var children = new ArrayList<>(section.children());
                    Collections.swap(children, index, index + 1);
                    final var sections = new ArrayList<>(p.sections());
                    sections.set(sections.indexOf(section), section.withChildren(children));
                    return p.withSections(sections);
                }));
            }
        }
        return passes;
    }
}

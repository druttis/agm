package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.module.AsmSymbol;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.verification.AsmFunctionVerifier.Contracts;
import org.dru.agm.asm.verification.AsmSequence;
import org.dru.agm.asm.verification.AsmSuperoptimizer;

import java.util.*;
import java.util.function.UnaryOperator;

public final class AsmOptimizer {
    private AsmOptimizer() {}

    public static AsmGlobalSize optimizeSize(final AsmProgramNode program, final AsmNasmFormat format,
                                             final int budget) {
        return AsmGlobalSize.search(program, format, budget, Set.of(), Optional.empty());
    }

    public static AsmProgramNode superoptimize(final AsmProgramNode program, final int budget) {
        final var sequence = AsmSequence.from(program);
        return AsmSuperoptimizer.discover(sequence, budget)
                .map(rule -> rule.after().program()).orElse(program);
    }

    /** Requires NASM. Other overloads remain independent of native tools. */
    public static AsmProgramNode optimize(final AsmProgramNode program, final AsmOptimizationGoal goal,
                                          final AsmProcessor cpu, final AsmNasmFormat format) {
        return AsmOptimizationSearch.search(program, goal, cpu, format, 8).program();
    }

    public static AsmProgramNode optimizeLoops(final AsmProgramNode program) {
        return AsmLoopOptimizer.optimize(program);
    }

    /** Supply all additional local entries. Requires unobservable private call frames. */
    public static AsmProgramNode optimizeFunctions(final AsmProgramNode program, final Set<AsmSymbol> entries) {
        return AsmFunctionOptimizer.optimize(program, entries);
    }

    public static AsmProgramNode optimize(final AsmProgramNode program) {
        return optimize(program, false);
    }

    /** Requires valid, private, non-wrapping buffers and masked floating-point exceptions. */
    public static AsmProgramNode vectorize(final AsmProgramNode program) {
        return optimize(AsmVectorizer.vectorize(program));
    }

    /** Requires masked exceptions and unobserved x87 status/last-instruction fields. */
    public static AsmProgramNode optimizeX87(final AsmProgramNode program, final int entryDepth) {
        return AsmX87OptimizationVisitor.optimize(program, entryDepth);
    }

    /** Enable only when SP-relative accesses refer to private, nonvolatile storage. */
    public static AsmProgramNode optimize(final AsmProgramNode program, final boolean privateStack) {
        return optimize(program, privateStack, Contracts.NONE);
    }

    /** Explicit external summaries only apply to private stack reuse. */
    public static AsmProgramNode optimize(final AsmProgramNode program, final boolean privateStack,
                                          final Contracts contracts) {
        Objects.requireNonNull(contracts);
        return converge(program, 128, List.of(
                new Pass("AsmSimdOptimizer", AsmSimdOptimizer::optimize),
                new Pass("AsmBranchOptimizer", AsmBranchOptimizer::optimize),
                new Pass("AsmRedundancyOptimizer", p -> AsmRedundancyOptimizer.optimize(p, privateStack, contracts)),
                new Pass("AsmInstructionOptimizer", p -> AsmInstructionOptimizer.optimize(p, privateStack)),
                new Pass("AsmPeepholeVisitor", AsmPeepholeVisitor::optimize),
                new Pass("AsmJumpOptimizationVisitor", AsmJumpOptimizationVisitor::optimize),
                new Pass("AsmDeadCodeVisitor", AsmDeadCodeVisitor::optimize)));
    }

    record Pass(String name, UnaryOperator<AsmProgramNode> transform) {}

    // Compare at round boundaries, where the next pass is always the same.
    // These passes retain data, reservations and alignment nodes by identity.
    private static Object snapshot(final AsmNode node) {
        return switch (node) {
            case AsmProgramNode p -> p.sections().stream().map(AsmOptimizer::snapshot).toList();
            case AsmSectionNode s -> List.of(s.section(), s.children().stream().map(AsmOptimizer::snapshot).toList());
            case AsmFunctionNode f -> List.of(f.symbol(), snapshot(f.body()));
            case AsmBlockNode b -> b.children().stream().map(AsmOptimizer::snapshot).toList();
            case AsmLabelNode l -> l.symbol();
            case AsmInstructionNode i -> List.of(i.opcode(), i.encoding(), i.operands());
            default -> node;
        };
    }

    static AsmProgramNode converge(final AsmProgramNode program, final int limit, final List<Pass> passes) {
        final var seen = new HashMap<Object, Integer>();
        final var history = new ArrayList<String>();
        var current = program;
        for (int round = 1; ; round++) {
            final var start = current;
            final var changed = new StringJoiner(", ");
            for (final var pass : passes) {
                final var next = pass.transform().apply(current);
                if (next != current) changed.add(pass.name());
                current = next;
            }
            if (changed.length() == 0) {
                AsmValidationVisitor.validate(current);
                return current;
            }
            history.add(changed.toString());
            if (round == 1) seen.put(snapshot(start), 0);
            final var previous = seen.putIfAbsent(snapshot(current), round);
            if (previous != null)
                throw new IllegalStateException("Optimization cycle " + previous + " -> " + round
                        + ", changing passes: " + history.subList(previous, round));
            if (round >= limit)
                throw new IllegalStateException("Optimization round limit " + limit + ", changing passes: " + changed);
        }
    }
}

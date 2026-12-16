package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.module.AsmSymbol;
import java.util.Set;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.verification.AsmSequence;
import org.dru.agm.asm.verification.AsmSuperoptimizer;

public final class AsmOptimizer {
    private AsmOptimizer() {}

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
        var current = program;
        while (true) {
            final var branches = AsmBranchOptimizer.optimize(AsmSimdOptimizer.optimize(current));
            final var instructions = AsmInstructionOptimizer.optimize(branches, privateStack);
            final var local = AsmPeepholeVisitor.optimize(instructions);
            final var jumps = AsmJumpOptimizationVisitor.optimize(local);
            final var next = AsmDeadCodeVisitor.optimize(jumps);
            if (next == current) {
                AsmValidationVisitor.validate(next);
                return next;
            }
            current = next;
        }
    }
}

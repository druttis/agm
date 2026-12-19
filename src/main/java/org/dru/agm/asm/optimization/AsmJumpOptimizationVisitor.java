package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.instruction.AsmEffects;

public final class AsmJumpOptimizationVisitor extends AsmInstructionPass {
    private AsmJumpOptimizationVisitor(final AsmProgramNode program) {
        super(program);
    }

    public static AsmProgramNode optimize(final AsmProgramNode program) {
        return new AsmJumpOptimizationVisitor(program).run();
    }

    @Override
    boolean discard(final int position) {
        final var site = graph.sites().get(position);
        final var flow = site.effects().flow();
        return (flow == AsmEffects.Flow.JUMP || flow == AsmEffects.Flow.BRANCH)
                && site.effects().writes().isEmpty() && site.adjacentNext() && Integer.valueOf(position + 1).equals(site.target());
    }
}

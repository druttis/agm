package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

public final class AsmPeepholeVisitor extends AsmInstructionPass {
    private final AsmLiveness live;

    private AsmPeepholeVisitor(final AsmProgramNode program) {
        super(program);
        live = AsmLiveness.analyze(graph);
    }

    public static AsmProgramNode optimize(final AsmProgramNode program) {
        return new AsmPeepholeVisitor(program).run();
    }

    @Override
    boolean discard(final int position) {
        return redundantMove(graph.sites().get(position).node(), graph.program().target().mode());
    }

    /** Independent of surrounding instructions and incoming register values. */
    public static boolean redundantMove(final AsmInstructionNode node, final AsmMode mode) {
        if (node.opcode() != MOV || node.operands().size() != 2 || !(node.operands().getFirst() instanceof AsmRegister r)
                || node.operands().getLast() != r)
            return false;
        // mov eax,eax clears the upper half of RAX in long mode.
        return mode != AsmMode.BITS64 || r.size() != AsmOperandSize.DWORD;
    }

    @Override
    AsmInstructionNode replace(final int position, final AsmInstructionNode node) {
        if (node.opcode() == MOV && node.operands().getFirst() instanceof AsmRegister r
                && node.operands().getLast() instanceof AsmImmediate i && i.value() == 0
                && Collections.disjoint(live.after().get(position).flags(), AsmEffects.ARITHMETIC)
                && safeUntilOverwrite(position))
            return new AsmInstructionNode(XOR, r, r);
        return node;
    }

    private boolean safeUntilOverwrite(final int position) {
        for (int i = position + 1; i < graph.sites().size(); i++) {
            final var effects = graph.sites().get(i).effects();
            if (effects.mayTrap() || effects.flow() != AsmEffects.Flow.NEXT)
                return false;
            if (effects.flagsWritten().containsAll(AsmEffects.ARITHMETIC))
                return true;
        }
        return false;
    }
}

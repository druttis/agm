package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.verification.AsmFunctionVerifier.Contracts;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Removes only operations whose complete effect already holds on every incoming path. */
public final class AsmRedundancyOptimizer extends AsmInstructionPass {
    private final BitSet removed = new BitSet();

    private AsmRedundancyOptimizer(final AsmProgramNode program, final boolean privateStack, final Contracts contracts) {
        super(program);
        if (graph.layoutSensitive()) return;
        final var symbols = AsmSymbolAnalysisVisitor.analyze(program);
        if (symbols.indirectControl() || symbols.references().stream().anyMatch(ref ->
                graph.labels().containsKey(ref.symbol()) && (ref.use() == AsmSymbolAnalysisVisitor.Use.ADDRESS
                        || ref.use() == AsmSymbolAnalysisVisitor.Use.MEMORY))) return;
        final var paths = AsmPathFacts.analyze(graph);
        paths.before().forEach((i, facts) -> {
            final var node = graph.sites().get(i).node();
            if (facts.comparison().filter(c -> c.matches(node)).isPresent()) removed.set(i);
            final var args = node.operands();
            if (args.size() != 2 || !(args.getFirst() instanceof AsmRegister dst)) return;
            if (node.opcode() == LEA && args.getLast().equals(facts.addresses().get(dst))) removed.set(i);
            if (node.opcode() == MOV && args.getLast() instanceof AsmImmediate imm) {
                // Equality of EAX alone does not establish that the high half of RAX is zero.
                if (program.target().mode() == AsmMode.BITS64 && dst.size() == AsmOperandSize.DWORD) return;
                final var range = facts.range(dst);
                final long mask = -1L >>> (64 - dst.size().bits());
                if (range.min() == range.max() && range.min() == (imm.value() & mask)) removed.set(i);
            }
        });
        if (privateStack) AsmAvailableLoads.analyze(graph, contracts).redundant().forEach(removed::set);
    }

    public static AsmProgramNode optimize(final AsmProgramNode program, final boolean privateStack,
                                          final Contracts contracts) {
        final var pass = new AsmRedundancyOptimizer(program, privateStack, contracts);
        return pass.removed.isEmpty() ? program : pass.run();
    }

    @Override
    boolean discard(final int position) {
        return removed.get(position);
    }
}

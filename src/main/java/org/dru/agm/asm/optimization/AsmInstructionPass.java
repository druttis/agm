package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** One pass per immutable snapshot. Instruction indices count occurrences, not identities. */
abstract class AsmInstructionPass extends AsmRewriterVisitor<Void> {
    final AsmControlFlow graph;
    private int index;

    AsmInstructionPass(final AsmProgramNode program) {
        graph = AsmControlFlow.build(program);
    }

    final AsmProgramNode run() {
        if (graph.layoutSensitive() || AsmSymbolAnalysisVisitor.analyze(graph.program()).indirectControl())
            return graph.program();
        return visitProgramNode(graph.program(), null);
    }

    private List<AsmNode> rewriteChildren(final List<AsmNode> nodes) {
        final var result = new ArrayList<AsmNode>(nodes.size());
        for (final var child : nodes) {
            if (child instanceof AsmInstructionNode && discard(index)) {
                index++;
                continue;
            }
            result.add(child.accept(this, null));
        }
        return result;
    }

    boolean discard(final int position) {
        return false;
    }

    AsmInstructionNode replace(final int position, final AsmInstructionNode instruction) {
        return instruction;
    }

    @Override
    public final AsmNode visitInstructionNode(final AsmInstructionNode node, final Void context) {
        return replace(index++, node);
    }

    @Override
    public final AsmNode visitBlockNode(final AsmBlockNode node, final Void context) {
        return node.withChildren(rewriteChildren(node.children()));
    }

    @Override
    public final AsmNode visitSectionNode(final AsmSectionNode node, final Void context) {
        return node.withChildren(rewriteChildren(node.children()));
    }
}

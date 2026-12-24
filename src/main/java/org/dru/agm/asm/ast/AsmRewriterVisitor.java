package org.dru.agm.asm.ast;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Rewrites children in source order and copies only paths containing replacements. */
public class AsmRewriterVisitor<D> implements AsmVisitor<AsmNode, D> {
    @Override
    public AsmNode visitInstructionNode(final AsmInstructionNode node, final D context) {
        return node;
    }

    protected <T extends AsmNode> T rewrite(final T node, final Class<T> type, final D context) {
        final var result = Objects.requireNonNull(node.accept(this, context), "Missing replacement");
        if (!type.isInstance(result))
            throw new IllegalArgumentException("Expected " + type.getSimpleName() + " replacement");
        return type.cast(result);
    }

    private <T extends AsmNode> List<T> rewriteList(final List<T> nodes, final Class<T> type, final D context) {
        List<T> changed = null;
        for (int i = 0; i < nodes.size(); i++) {
            final var original = nodes.get(i);
            final var replacement = rewrite(original, type, context);
            if (replacement != original) {
                if (changed == null)
                    changed = new ArrayList<>(nodes);
                changed.set(i, replacement);
            }
        }
        return changed == null ? nodes : changed;
    }

    @Override
    public AsmProgramNode visitProgramNode(final AsmProgramNode node, final D context) {
        return node.withSections(rewriteList(node.sections(), AsmSectionNode.class, context));
    }

    @Override
    public AsmNode visitSectionNode(final AsmSectionNode node, final D context) {
        return node.withChildren(rewriteList(node.children(), AsmNode.class, context));
    }

    @Override
    public AsmNode visitFunctionNode(final AsmFunctionNode node, final D context) {
        return node.withBody(rewrite(node.body(), AsmBlockNode.class, context));
    }

    @Override
    public AsmNode visitBlockNode(final AsmBlockNode node, final D context) {
        return node.withChildren(rewriteList(node.children(), AsmNode.class, context));
    }

    @Override
    public AsmNode visitLabelNode(final AsmLabelNode node, final D context) {
        return node;
    }

    @Override
    public AsmNode visitTimesNode(final AsmTimesNode node, final D context) {
        final var unit = (AsmDataNode) node.unit().accept(this, context);
        return unit == node.unit() ? node : new AsmTimesNode(node.count(), unit);
    }

    @Override
    public AsmNode visitDataNode(final AsmDataNode node, final D context) {
        return node;
    }

    @Override
    public AsmNode visitReserveNode(final AsmReserveNode node, final D context) {
        return node;
    }

    @Override
    public AsmNode visitAlignNode(final AsmAlignNode node, final D context) {
        return node;
    }
}

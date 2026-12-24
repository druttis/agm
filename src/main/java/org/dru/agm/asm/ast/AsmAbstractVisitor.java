package org.dru.agm.asm.ast;

import java.util.List;

/** Depth-first traversal in source order. Override visitNode for a preorder callback. */
public abstract class AsmAbstractVisitor<R, D> implements AsmVisitor<R, D> {
    @Override
    public R visitInstructionNode(final AsmInstructionNode node, final D context) {
        return visitNode(node, context);
    }

    protected R visitNode(final AsmNode node, final D context) {
        return null;
    }

    /** By default the last visited node supplies the result. */
    protected R combine(final R previous, final R next) {
        return next;
    }

    private R traverse(final AsmNode node, final List<? extends AsmNode> children, final D context) {
        var result = visitNode(node, context);
        for (final var child : children)
            result = combine(result, child.accept(this, context));
        return result;
    }

    @Override
    public R visitProgramNode(final AsmProgramNode node, final D context) {
        return traverse(node, node.sections(), context);
    }

    @Override
    public R visitSectionNode(final AsmSectionNode node, final D context) {
        return traverse(node, node.children(), context);
    }

    @Override
    public R visitFunctionNode(final AsmFunctionNode node, final D context) {
        return combine(visitNode(node, context), node.body().accept(this, context));
    }

    @Override
    public R visitBlockNode(final AsmBlockNode node, final D context) {
        return traverse(node, node.children(), context);
    }

    @Override
    public R visitLabelNode(final AsmLabelNode node, final D context) {
        return visitNode(node, context);
    }

    @Override
    public R visitTimesNode(final AsmTimesNode node, final D context) {
        return combine(visitNode(node, context), node.unit().accept(this, context));
    }

    @Override
    public R visitDataNode(final AsmDataNode node, final D context) {
        return visitNode(node, context);
    }

    @Override
    public R visitReserveNode(final AsmReserveNode node, final D context) {
        return visitNode(node, context);
    }

    @Override
    public R visitAlignNode(final AsmAlignNode node, final D context) {
        return visitNode(node, context);
    }
}

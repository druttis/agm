package org.dru.agm.asm.source;

/** Default traversal visits every physical spelling in source order, including inactive branches. */
@FunctionalInterface
public interface AsmSourceVisitor<D> {
    void visitLine(AsmSourceLine line, D context);

    default void visitAll(final Iterable<AsmSourceNode> nodes, final D context) {
        for (final var node : nodes)
            node.accept(this, context);
    }

    default void visitRawLineNode(final AsmRawLineNode node, final D context) {
        visitLine(node.line(), context);
    }

    default void visitDefineNode(final AsmDefineNode node, final D context) {
        visitLine(node.line(), context);
    }

    default void visitUndefNode(final AsmUndefNode node, final D context) {
        visitLine(node.line(), context);
    }

    default void visitAssignNode(final AsmAssignNode node, final D context) {
        visitLine(node.line(), context);
    }

    default void visitIncludeNode(final AsmIncludeNode node, final D context) {
        visitLine(node.line(), context);
    }

    default void visitMacroNode(final AsmMacroNode node, final D context) {
        visitLine(node.line(), context);
        visitAll(node.body(), context);
        visitLine(node.closing(), context);
    }

    default void visitMacroCallNode(final AsmMacroCallNode node, final D context) {
        visitLine(node.line(), context);
    }

    default void visitRepeatNode(final AsmRepeatNode node, final D context) {
        visitLine(node.line(), context);
        visitAll(node.body(), context);
        visitLine(node.closing(), context);
    }

    default void visitConditionalNode(final AsmConditionalNode node, final D context) {
        for (final var branch : node.branches()) {
            visitLine(branch.line(), context);
            visitAll(branch.body(), context);
        }
        visitLine(node.closing(), context);
    }
}

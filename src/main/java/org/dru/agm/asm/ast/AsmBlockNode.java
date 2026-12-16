package org.dru.agm.asm.ast;

import java.util.List;

public final class AsmBlockNode extends AsmNode {
    private final List<AsmNode> children;

    public AsmBlockNode(final List<? extends AsmNode> children) {
        this.children = copyChildren(children, false);
    }

    public List<AsmNode> children() {
        return children;
    }

    public AsmBlockNode withChildren(final List<? extends AsmNode> children) {
        return sameNodes(this.children, children) ? this : new AsmBlockNode(children);
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitBlockNode(this, context);
    }
}

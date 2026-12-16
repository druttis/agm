package org.dru.agm.asm.ast;

import org.dru.agm.asm.module.AsmSection;

import java.util.List;
import java.util.Objects;

public final class AsmSectionNode extends AsmNode {
    private final AsmSection section;
    private final List<AsmNode> children;

    public AsmSectionNode(final AsmSection section, final List<? extends AsmNode> children) {
        this.section = Objects.requireNonNull(section, "section");
        this.children = copyChildren(children, true);
    }

    public AsmSection section() {
        return section;
    }

    public List<AsmNode> children() {
        return children;
    }

    public AsmSectionNode withChildren(final List<? extends AsmNode> children) {
        return sameNodes(this.children, children) ? this : new AsmSectionNode(section, children);
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitSectionNode(this, context);
    }
}

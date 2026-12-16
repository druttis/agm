package org.dru.agm.asm.ast;

import org.dru.agm.asm.module.AsmSymbolTable;
import org.dru.agm.asm.x86.AsmTarget;

import java.util.List;
import java.util.Objects;

public final class AsmProgramNode extends AsmNode {
    private final AsmTarget target;
    private final AsmSymbolTable symbols;
    private final List<AsmSectionNode> sections;

    public AsmProgramNode(final AsmTarget target, final AsmSymbolTable symbols,
                          final List<AsmSectionNode> sections) {
        this.target = Objects.requireNonNull(target, "target");
        this.symbols = Objects.requireNonNull(symbols, "symbols");
        this.sections = List.copyOf(sections);
    }

    public AsmTarget target() {
        return target;
    }

    public AsmSymbolTable symbols() {
        return symbols;
    }

    public List<AsmSectionNode> sections() {
        return sections;
    }

    public AsmProgramNode withSections(final List<AsmSectionNode> sections) {
        return sameNodes(this.sections, sections) ? this : new AsmProgramNode(target, symbols, sections);
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitProgramNode(this, context);
    }
}

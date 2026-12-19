package org.dru.agm.asm.source;

import java.util.*;

public record AsmConditionalNode(List<Branch> branches, AsmSourceLine closing) implements AsmSourceNode {
    public record Branch(AsmSourceLine line, List<AsmSourceNode> body) {
        public Branch {
            Objects.requireNonNull(line);
            body = List.copyOf(body);
        }

        public String directive() { return line.content().getFirst().value(); }
        public List<AsmSourceToken> condition() { return line.arguments(); }
    }

    public AsmConditionalNode {
        branches = List.copyOf(branches);
        if (branches.isEmpty())
            throw new IllegalArgumentException("Expected a conditional branch");
        Objects.requireNonNull(closing);
    }

    @Override
    public AsmSourceLine line() { return branches.getFirst().line(); }

    @Override
    public AsmSourceSpan span() { return line().span().through(closing.span()); }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitConditionalNode(this, context);
    }
}

package org.dru.agm.asm.source;

import java.util.*;

public record AsmRepeatNode(AsmSourceLine line, List<AsmSourceToken> count,
                            List<AsmSourceNode> body, AsmSourceLine closing) implements AsmSourceNode {
    public AsmRepeatNode {
        Objects.requireNonNull(line);
        count = List.copyOf(count);
        body = List.copyOf(body);
        Objects.requireNonNull(closing);
    }

    @Override
    public AsmSourceSpan span() { return line().span().through(closing.span()); }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitRepeatNode(this, context);
    }
}

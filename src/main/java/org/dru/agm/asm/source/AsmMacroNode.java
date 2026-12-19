package org.dru.agm.asm.source;

import java.util.*;

public record AsmMacroNode(AsmSourceLine line, String name, boolean ignoreCase, List<AsmSourceToken> parameters,
                           List<AsmSourceNode> body, AsmSourceLine closing) implements AsmSourceNode {
    public AsmMacroNode {
        Objects.requireNonNull(line);
        Objects.requireNonNull(name);
        parameters = List.copyOf(parameters);
        body = List.copyOf(body);
        Objects.requireNonNull(closing);
    }

    @Override
    public AsmSourceSpan span() { return line().span().through(closing.span()); }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitMacroNode(this, context);
    }
}

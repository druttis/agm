package org.dru.agm.asm.source;

import java.util.*;

public record AsmAssignNode(AsmSourceLine line, String name, List<AsmSourceToken> expression) implements AsmSourceNode {
    public AsmAssignNode {
        Objects.requireNonNull(line);
        Objects.requireNonNull(name);
        expression = List.copyOf(expression);
    }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitAssignNode(this, context);
    }
}

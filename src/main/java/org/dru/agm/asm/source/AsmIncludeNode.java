package org.dru.agm.asm.source;

import java.util.*;

public record AsmIncludeNode(AsmSourceLine line, List<AsmSourceToken> path) implements AsmSourceNode {
    public AsmIncludeNode {
        Objects.requireNonNull(line);
        path = List.copyOf(path);
    }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitIncludeNode(this, context);
    }
}

package org.dru.agm.asm.source;

import java.util.*;

public record AsmUndefNode(AsmSourceLine line, String name) implements AsmSourceNode {
    public AsmUndefNode {
        Objects.requireNonNull(line);
        Objects.requireNonNull(name);
    }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitUndefNode(this, context);
    }
}

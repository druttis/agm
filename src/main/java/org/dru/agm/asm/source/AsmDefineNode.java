package org.dru.agm.asm.source;

import java.util.*;

public record AsmDefineNode(AsmSourceLine line, String name, boolean ignoreCase, List<AsmSourceToken> replacement) implements AsmSourceNode {
    public AsmDefineNode {
        Objects.requireNonNull(line);
        Objects.requireNonNull(name);
        replacement = List.copyOf(replacement);
    }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitDefineNode(this, context);
    }
}

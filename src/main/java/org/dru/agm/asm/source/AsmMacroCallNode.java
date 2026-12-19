package org.dru.agm.asm.source;

import java.util.*;

public record AsmMacroCallNode(AsmSourceLine line, String name, List<List<AsmSourceToken>> arguments) implements AsmSourceNode {
    public AsmMacroCallNode {
        Objects.requireNonNull(line);
        Objects.requireNonNull(name);
        arguments = arguments.stream().map(List::copyOf).toList();
    }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitMacroCallNode(this, context);
    }
}

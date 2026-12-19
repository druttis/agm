package org.dru.agm.asm.source;

import java.util.*;

public record AsmRawLineNode(AsmSourceLine line) implements AsmSourceNode {
    public AsmRawLineNode {
        Objects.requireNonNull(line);
    }

    @Override
    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitRawLineNode(this, context);
    }
}

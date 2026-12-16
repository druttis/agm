package org.dru.agm.asm.ast;

import org.dru.agm.asm.module.AsmBinding;
import org.dru.agm.asm.module.AsmSymbol;

import java.util.Objects;

public final class AsmLabelNode extends AsmNode {
    private final AsmSymbol symbol;

    public AsmLabelNode(final AsmSymbol symbol) {
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        if (symbol.binding() == AsmBinding.EXTERN)
            throw new IllegalArgumentException("Cannot define an external symbol");
    }

    public AsmSymbol symbol() {
        return symbol;
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitLabelNode(this, context);
    }
}

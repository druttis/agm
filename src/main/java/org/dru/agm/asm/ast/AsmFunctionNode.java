package org.dru.agm.asm.ast;

import org.dru.agm.asm.module.AsmBinding;
import org.dru.agm.asm.module.AsmSymbol;
import org.dru.agm.asm.module.AsmSymbolKind;

import java.util.Objects;

/** Defines the function entry symbol before its body. */
public final class AsmFunctionNode extends AsmNode {
    private final AsmSymbol symbol;
    private final AsmBlockNode body;

    public AsmFunctionNode(final AsmSymbol symbol, final AsmBlockNode body) {
        this.symbol = Objects.requireNonNull(symbol, "symbol");
        this.body = Objects.requireNonNull(body, "body");
        if (symbol.kind() != AsmSymbolKind.FUNCTION || symbol.binding() == AsmBinding.EXTERN)
            throw new IllegalArgumentException("Expected a defined function symbol");
    }

    public AsmSymbol symbol() {
        return symbol;
    }

    public AsmBlockNode body() {
        return body;
    }

    public AsmFunctionNode withBody(final AsmBlockNode body) {
        return this.body == body ? this : new AsmFunctionNode(symbol, body);
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitFunctionNode(this, context);
    }
}

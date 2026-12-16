package org.dru.agm.asm.operand;

import org.dru.agm.asm.module.AsmSymbol;

import java.util.Objects;

public record AsmSymbolReference(AsmSymbol symbol, long addend) implements AsmOperand {
    public AsmSymbolReference {
        Objects.requireNonNull(symbol, "symbol");
    }

    public AsmSymbolReference(final AsmSymbol symbol) {
        this(symbol, 0);
    }
}

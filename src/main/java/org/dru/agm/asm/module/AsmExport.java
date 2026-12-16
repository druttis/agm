package org.dru.agm.asm.module;

import java.util.Objects;

/** One public name in the linked image. A symbol can have several aliases. */
public record AsmExport(AsmSymbol symbol, String exportedName) {
    public AsmExport {
        Objects.requireNonNull(symbol, "symbol");
        if (symbol.binding() != AsmBinding.GLOBAL)
            throw new IllegalArgumentException("Expected a global definition: " + symbol.name());
        if (exportedName.isBlank())
            throw new IllegalArgumentException("Empty export name");
    }

    public AsmExport(final AsmSymbol symbol) {
        this(symbol, symbol.name());
    }
}

package org.dru.agm.asm.module;

import java.util.Objects;

/** A module-level name. Definition positions belong to the AST. */
public record AsmSymbol(String name, AsmBinding binding, AsmSymbolKind kind) {
    public AsmSymbol {
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(kind, "kind");
        if (name.isBlank())
            throw new IllegalArgumentException("Empty symbol name");
    }

    public AsmSymbol(final String name, final AsmBinding binding) {
        this(name, binding, AsmSymbolKind.LABEL);
    }
}

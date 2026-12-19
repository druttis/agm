package org.dru.agm.asm.module;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Ordered, independent namespaces for module symbols and public export names. */
public final class AsmSymbolTable {
    private final Map<String, AsmSymbol> symbols;
    private final Map<String, AsmExport> exports;
    private final Map<String, Long> constants;

    public Map<String, Long> constants() {
        return constants;
    }

    public AsmSymbolTable(final List<AsmSymbol> symbols, final List<AsmExport> exports) {
        this(symbols, exports, Map.of());
    }

    public AsmSymbolTable(final List<AsmSymbol> symbols, final List<AsmExport> exports,
                          final Map<String, Long> constants) {
        this.constants = Collections.unmodifiableMap(new LinkedHashMap<>(constants));
        for (final var entry : constants.entrySet()) {
            if (!entry.getKey().matches("[a-zA-Z_?][a-zA-Z0-9_.$#@?]*") || entry.getValue() == null)
                throw new IllegalArgumentException("Invalid constant " + entry.getKey());
        }
        final var byName = new LinkedHashMap<String, AsmSymbol>();
        for (final var symbol : symbols) {
            if (constants.containsKey(symbol.name()) || byName.putIfAbsent(symbol.name(), symbol) != null)
                throw new IllegalArgumentException("Duplicate symbol: " + symbol.name());
        }
        final var byExport = new LinkedHashMap<String, AsmExport>();
        for (final var export : exports) {
            final var symbol = export.symbol();
            if (!symbol.equals(byName.get(symbol.name())))
                throw new IllegalArgumentException("Undeclared or conflicting export target: " + symbol.name());
            if (byExport.putIfAbsent(export.exportedName(), export) != null)
                throw new IllegalArgumentException("Duplicate export: " + export.exportedName());
        }
        this.symbols = Collections.unmodifiableMap(byName);
        this.exports = Collections.unmodifiableMap(byExport);
    }

    public Map<String, AsmSymbol> symbols() {
        return symbols;
    }

    public Map<String, AsmExport> exports() {
        return exports;
    }
}

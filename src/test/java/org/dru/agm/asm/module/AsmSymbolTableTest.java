package org.dru.agm.asm.module;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.dru.agm.asm.module.AsmBinding.*;
import static org.dru.agm.asm.module.AsmSymbolKind.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmSymbolTableTest {
    @Test
    void moduleKeepsPublicApiSeparateFromLinkage() {
        final var local = new AsmSymbol("helper", LOCAL, FUNCTION);
        final var shared = new AsmSymbol("shared", GLOBAL, FUNCTION);
        final var api = new AsmSymbol("_calculate", GLOBAL, FUNCTION);
        final var external = new AsmSymbol("malloc", EXTERN, FUNCTION);
        final var data = new AsmSymbol("version", GLOBAL, DATA);
        final var symbols = new ArrayList<>(List.of(local, shared, api, external, data));
        final var exports = new ArrayList<>(List.of(new AsmExport(api, "calculate"),
                new AsmExport(api, "calculate_v1"), new AsmExport(data)));
        final var table = new AsmSymbolTable(symbols, exports);
        symbols.clear();
        exports.clear();

        assertEquals(List.of(local, shared, api, external, data), List.copyOf(table.symbols().values()));
        assertEquals(EXTERN, table.symbols().get("malloc").binding());
        assertEquals(GLOBAL, table.symbols().get("shared").binding());
        assertEquals(List.of("calculate", "calculate_v1", "version"), List.copyOf(table.exports().keySet()));
        assertEquals(api, table.exports().get("calculate").symbol());
        assertEquals(api, table.exports().get("calculate_v1").symbol());
        assertEquals(data, table.exports().get("version").symbol());
        assertThrows(UnsupportedOperationException.class, () -> table.symbols().clear());
        assertThrows(UnsupportedOperationException.class, () -> table.exports().clear());
    }

    @Test
    void rejectsInvalidBindingsAndNames() {
        assertThrows(IllegalArgumentException.class, () -> new AsmSymbol(" ", LOCAL));
        assertThrows(IllegalArgumentException.class, () -> new AsmExport(new AsmSymbol("a", LOCAL)));
        assertThrows(IllegalArgumentException.class, () -> new AsmExport(new AsmSymbol("a", EXTERN)));
        assertThrows(IllegalArgumentException.class, () -> new AsmExport(new AsmSymbol("a", GLOBAL), ""));
    }

    @Test
    void rejectsConflictsAndUnresolvedExports() {
        final var a = new AsmSymbol("a", GLOBAL, FUNCTION);
        final var b = new AsmSymbol("b", GLOBAL, DATA);
        final var alias = new AsmExport(a, "public");
        assertThrows(IllegalArgumentException.class, () -> new AsmSymbolTable(
                List.of(a, new AsmSymbol("a", EXTERN)), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new AsmSymbolTable(List.of(b), List.of(alias)));
        assertThrows(IllegalArgumentException.class, () -> new AsmSymbolTable(
                List.of(new AsmSymbol("a", GLOBAL, DATA)), List.of(alias)));
        assertThrows(IllegalArgumentException.class, () -> new AsmSymbolTable(
                List.of(a, b), List.of(alias, new AsmExport(b, "public"))));
    }
}

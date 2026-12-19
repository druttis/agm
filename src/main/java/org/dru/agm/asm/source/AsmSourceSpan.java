package org.dru.agm.asm.source;

import java.nio.file.Path;
import java.util.Objects;

/** One-based physical line and column, zero-based half-open UTF-16 offsets excluding the BOM. */
public record AsmSourceSpan(Path file, int line, int column, int start, int end) {
    public AsmSourceSpan {
        Objects.requireNonNull(file);
        if (line < 1 || column < 1 || start < 0 || end < start)
            throw new IllegalArgumentException("Invalid source interval");
    }

    public AsmSourceSpan through(final AsmSourceSpan last) {
        if (!file.equals(last.file) || last.start < start)
            throw new IllegalArgumentException("Unordered source intervals");
        return new AsmSourceSpan(file, line, column, start, last.end);
    }
}

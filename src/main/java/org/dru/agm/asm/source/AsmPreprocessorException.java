package org.dru.agm.asm.source;

import java.util.List;

public final class AsmPreprocessorException extends IllegalArgumentException {
    public enum Kind { SYNTAX, UNSUPPORTED, INCLUDE, LIMIT }

    private final Kind kind;
    private final AsmSourceSpan span;
    private final List<AsmExpansion.Frame> trace;

    AsmPreprocessorException(final Kind kind, final AsmSourceSpan span, final List<AsmExpansion.Frame> trace,
                             final String message) {
        super(span.file() + ":" + span.line() + ":" + span.column() + ": " + message);
        this.kind = kind;
        this.span = span;
        this.trace = List.copyOf(trace);
    }

    public Kind kind() { return kind; }
    public AsmSourceSpan span() { return span; }
    public List<AsmExpansion.Frame> trace() { return trace; }
}

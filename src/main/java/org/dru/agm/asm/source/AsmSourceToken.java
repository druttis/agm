package org.dru.agm.asm.source;

import java.util.Objects;

public record AsmSourceToken(Kind kind, String text, AsmSourceSpan span) {
    public enum Kind {
        WHITESPACE, NEWLINE, CONTINUATION, COMMENT, IDENTIFIER, DIRECTIVE, PARAMETER,
        NUMBER, STRING, OPERATOR, PUNCTUATION, UNKNOWN
    }

    public AsmSourceToken {
        Objects.requireNonNull(kind);
        if (text.isEmpty() || text.length() != span.end() - span.start())
            throw new IllegalArgumentException("Token does not match source interval");
    }

    public boolean trivia() {
        return switch (kind) {
            case WHITESPACE, NEWLINE, CONTINUATION, COMMENT -> true;
            default -> false;
        };
    }

    /** Logical spelling, including quotes but excluding physical line splices. */
    public String value() {
        return text.indexOf('\\') < 0 ? text : text.replace("\\\r\n", "").replace("\\\r", "").replace("\\\n", "");
    }
}

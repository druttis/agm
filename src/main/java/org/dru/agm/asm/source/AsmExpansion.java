package org.dru.agm.asm.source;

import java.util.*;
import java.util.stream.Collectors;

/** Expanded logical lines, in execution order, with physical source locations. */
public record AsmExpansion(List<Line> lines) {
    public AsmExpansion {
        lines = List.copyOf(lines);
    }

    public enum Kind { INCLUDE, MACRO, DEFINE, REPEAT }

    public record Frame(Kind kind, AsmSourceSpan definition, AsmSourceSpan invocation) {
        public Frame {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(definition);
            Objects.requireNonNull(invocation);
        }
    }

    public record Token(AsmSourceToken.Kind kind, String value, AsmSourceSpan origin) {
        public Token {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(value);
            Objects.requireNonNull(origin);
        }

        static Token from(final AsmSourceToken token) {
            return new Token(token.kind(), token.value(), token.span());
        }
    }

    public record Line(List<Token> tokens, AsmSourceSpan origin, List<Frame> trace) {
        public Line {
            tokens = List.copyOf(tokens);
            Objects.requireNonNull(origin);
            trace = List.copyOf(trace);
        }

        public String text() {
            return tokens.stream().map(Token::value).collect(Collectors.joining(" "));
        }
    }

    public String text() {
        return lines.stream().map(Line::text).collect(Collectors.joining("\n", "", lines.isEmpty() ? "" : "\n"));
    }
}

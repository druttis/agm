package org.dru.agm.asm.source;

import java.nio.charset.*;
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

    public record Token(AsmSourceToken.Kind kind, String value, AsmSourceSpan origin, Charset charset) {
        public Token(final AsmSourceToken.Kind kind, final String value, final AsmSourceSpan origin) {
            this(kind, value, origin, StandardCharsets.UTF_8);
        }

        public Token {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(value);
            Objects.requireNonNull(charset);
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
            final var text = tokens.stream().map(Token::value).collect(Collectors.joining(" "));
            return !tokens.isEmpty() && tokens.getFirst().value().equalsIgnoreCase("section")
                    ? text.replace(" = ", "=") : text;
        }
    }

    boolean sameContent(final AsmExpansion other) {
        if (lines.size() != other.lines.size()) return false;
        for (int i = 0; i < lines.size(); i++) {
            final var left = lines.get(i).tokens();
            final var right = other.lines.get(i).tokens();
            if (left.size() != right.size()) return false;
            for (int j = 0; j < left.size(); j++) {
                final var a = left.get(j);
                final var b = right.get(j);
                if (a.kind() != b.kind() || !a.value().equals(b.value())) return false;
                if (a.kind() == AsmSourceToken.Kind.STRING && !a.charset().equals(b.charset())
                        && !Arrays.equals(a.value().getBytes(a.charset()), b.value().getBytes(b.charset())))
                    return false;
            }
        }
        return true;
    }

    public String text() {
        return lines.stream().map(Line::text).collect(Collectors.joining("\n", "", lines.isEmpty() ? "" : "\n"));
    }
}

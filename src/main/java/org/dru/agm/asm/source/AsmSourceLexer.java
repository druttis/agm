package org.dru.agm.asm.source;

import java.nio.file.Path;
import java.util.*;

import static org.dru.agm.asm.source.AsmSourceToken.Kind.*;

/** Scan the logical character stream while retaining contiguous physical source spans. */
final class AsmSourceLexer {
    private static final Set<String> PAIRS = Set.of("<<", ">>", "==", "!=", "<>", "<=", ">=",
            "&&", "||", "^^", "//", "%%", "%+", "%!", "%?", "::");
    private final Path file;
    private final String source;
    private int offset;
    private int line = 1;
    private int lineStart;

    AsmSourceLexer(final Path file, final String source) {
        this.file = file;
        this.source = source;
    }

    List<AsmSourceLine> scan() {
        final var lines = new ArrayList<AsmSourceLine>();
        final var tokens = new ArrayList<AsmSourceToken>();
        while (offset < source.length()) {
            final int start = offset;
            final int row = line;
            final int column = start - lineStart + 1;
            final var kind = scanToken();
            tokens.add(new AsmSourceToken(kind, source.substring(start, offset),
                    new AsmSourceSpan(file, row, column, start, offset)));
            if (kind == NEWLINE) {
                lines.add(new AsmSourceLine(tokens));
                tokens.clear();
            }
        }
        if (!tokens.isEmpty())
            lines.add(new AsmSourceLine(tokens));
        return List.copyOf(lines);
    }

    private int raw(final int pos) {
        return pos < source.length() ? source.charAt(pos) : -1;
    }

    private static boolean newline(final int c) {
        return c == '\r' || c == '\n';
    }

    private int afterNewline(final int pos) {
        return pos + (raw(pos) == '\r' && raw(pos + 1) == '\n' ? 2 : 1);
    }

    private boolean splice(final int pos) {
        return raw(pos) == '\\' && newline(raw(pos + 1));
    }

    private void endLine() {
        offset = afterNewline(offset);
        lineStart = offset;
        line++;
    }

    private int peek(final int ahead) {
        int pos = offset;
        for (int i = 0; ; i++) {
            while (splice(pos))
                pos = afterNewline(pos + 1);
            if (i == ahead)
                return raw(pos);
            pos++;
        }
    }

    private int take() {
        while (splice(offset)) {
            offset++;
            endLine();
        }
        return source.charAt(offset++);
    }

    private static boolean nameStart(final int c) {
        return Character.isLetter(c) || "_.?@".indexOf(c) >= 0;
    }

    private static boolean namePart(final int c) {
        return nameStart(c) || Character.isDigit(c) || c == '$' || c == '#';
    }

    private void name() {
        while (namePart(peek(0)))
            take();
    }

    private void number(final int first) {
        final boolean hex = first == '$' || first == '0' && "xXhH".indexOf(peek(0)) >= 0;
        while (true) {
            final int c = peek(0);
            if (!Character.isLetterOrDigit(c) && c != '_' && c != '.')
                break;
            take();
            if ((hex ? "pP" : "eE").indexOf(c) >= 0 && "+-".indexOf(peek(0)) >= 0
                    && Character.isDigit(peek(1)))
                take();
        }
    }

    private AsmSourceToken.Kind scanToken() {
        if (splice(offset)) {
            offset++;
            endLine();
            return CONTINUATION;
        }
        if (newline(raw(offset))) {
            endLine();
            return NEWLINE;
        }
        final int first = take();
        if (Character.isWhitespace(first)) {
            while (!splice(offset) && !newline(raw(offset)) && Character.isWhitespace(raw(offset)))
                take();
            return WHITESPACE;
        }
        if (first == ';') {
            while (peek(0) >= 0 && !newline(peek(0)))
                take();
            return COMMENT;
        }
        if (first == '\'' || first == '"' || first == '`') {
            while (peek(0) >= 0 && !newline(peek(0))) {
                final int c = take();
                if (c == first)
                    break;
                if (first == '`' && c == '\\' && peek(0) >= 0 && !newline(peek(0)))
                    take();
            }
            return STRING;
        }
        final int next = peek(0);
        if (Character.isDigit(first) || first == '$' && Character.isDigit(next)) {
            number(first);
            return NUMBER;
        }
        if (first == '%') {
            if (Character.isDigit(next) || (next == '-' || next == '+') && Character.isDigit(peek(1))) {
                take();
                while (Character.isDigit(peek(0)))
                    take();
                return PARAMETER;
            }
            if (next == '{') {
                take();
                while (peek(0) >= 0 && !newline(peek(0))) {
                    if (take() == '}')
                        break;
                }
                return PARAMETER;
            }
            if (next == '$' || next == '%' && nameStart(peek(1))) {
                take();
                name();
                return IDENTIFIER;
            }
            if (nameStart(next)) {
                name();
                return DIRECTIVE;
            }
        }
        if (nameStart(first) && (first != '?' || namePart(next)) || first == '$' && nameStart(next)) {
            name();
            return IDENTIFIER;
        }
        if (first == '$' && next == '$') {
            take();
            return OPERATOR;
        }
        if (next >= 0 && PAIRS.contains("" + (char) first + (char) next)) {
            take();
            if ((first == '<' || first == '>') && next == first && peek(0) == first
                    || first == '<' && next == '=' && peek(0) == '>')
                take();
            return OPERATOR;
        }
        if (",:()[]{}".indexOf(first) >= 0)
            return PUNCTUATION;
        return "+-*/%~&|^!=<>?$".indexOf(first) >= 0 ? OPERATOR : UNKNOWN;
    }
}

package org.dru.agm.asm.source;

import org.dru.agm.asm.source.AsmExpansion.Token;

import java.util.*;

final class AsmMacroArguments {
    private AsmMacroArguments() {}

    static List<List<Token>> split(final List<Token> tokens) {
        if (tokens.isEmpty())
            return List.of();
        final var result = new ArrayList<List<Token>>();
        final var expected = new ArrayDeque<String>();
        int start = 0;
        for (int i = 0; i < tokens.size(); i++) {
            final var value = tokens.get(i).value();
            switch (value) {
                case "(" -> expected.push(")");
                case "{" -> expected.push("}");
                case "[" -> expected.push("]");
                case ")", "}", "]" -> {
                    if (expected.isEmpty() || !expected.pop().equals(value))
                        throw new IllegalArgumentException("Unmatched " + value);
                }
                case "," -> {
                    if (expected.isEmpty()) {
                        result.add(argument(tokens, start, i));
                        start = i + 1;
                    }
                }
            }
        }
        if (!expected.isEmpty())
            throw new IllegalArgumentException("Expected " + expected.peek());
        result.add(argument(tokens, start, tokens.size()));
        return List.copyOf(result);
    }

    private static List<Token> argument(final List<Token> tokens, final int start, final int end) {
        if (end - start >= 2 && tokens.get(start).value().equals("{") && tokens.get(end - 1).value().equals("}"))
            return List.copyOf(tokens.subList(start + 1, end - 1));
        return List.copyOf(tokens.subList(start, end));
    }

    static int closing(final List<Token> tokens, final int open) {
        int depth = 0;
        for (int i = open; i < tokens.size(); i++) {
            switch (tokens.get(i).value()) {
                case "(" -> depth++;
                case ")" -> {
                    if (--depth == 0)
                        return i;
                }
            }
        }
        throw new IllegalArgumentException("Expected )");
    }
}

package org.dru.agm.asm.source;

import java.util.*;
import java.util.stream.Collectors;

/** One logical line including its original indentation, comments and final line break, if any. */
public record AsmSourceLine(List<AsmSourceToken> tokens) {
    public AsmSourceLine {
        tokens = List.copyOf(tokens);
        if (tokens.isEmpty())
            throw new IllegalArgumentException("A line needs at least one token");
    }

    public AsmSourceSpan span() {
        return tokens.getFirst().span().through(tokens.getLast().span());
    }

    public String text() {
        return tokens.stream().map(AsmSourceToken::text).collect(Collectors.joining());
    }

    public List<AsmSourceToken> content() {
        return tokens.stream().filter(t -> !t.trivia()).toList();
    }

    public List<AsmSourceToken> arguments() {
        return content().stream().skip(1).toList();
    }
}

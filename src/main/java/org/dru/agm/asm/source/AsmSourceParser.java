package org.dru.agm.asm.source;

import java.util.*;

import static org.dru.agm.asm.source.AsmSourceToken.Kind.*;

/** Recognizes syntax only. No definitions are evaluated and no files are included. */
final class AsmSourceParser {
    private static final Set<String> CONDITIONS = Set.of("%if", "%ifdef", "%ifndef", "%ifidn", "%ifnidn",
            "%ifidni", "%ifnidni", "%ifnum", "%ifnnum", "%ifstr", "%ifnstr", "%ifid", "%ifnid",
            "%ifmacro", "%ifnmacro", "%ifctx", "%ifnctx", "%ifempty", "%ifnempty");
    private final Set<String> macros = new HashSet<>();
    private final Set<String> insensitive = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private final Deque<Block> stack = new ArrayDeque<>();
    private final List<AsmSourceNode> root = new ArrayList<>();

    private static final class Block {
        private final AsmSourceLine opening;
        private final String end;
        private final List<AsmConditionalNode.Branch> branches = new ArrayList<>();
        private final List<AsmSourceNode> body = new ArrayList<>();
        private AsmSourceLine header;

        private Block(final AsmSourceLine opening, final String end) {
            this.opening = opening;
            header = opening;
            this.end = end;
        }

        private void branch(final AsmSourceLine next) {
            branches.add(new AsmConditionalNode.Branch(header, body));
            body.clear();
            header = next;
        }

        private AsmSourceNode close(final AsmSourceLine closing) {
            final var words = opening.content();
            return switch (end) {
                case "%endif" -> {
                    branch(closing);
                    yield new AsmConditionalNode(branches, closing);
                }
                case "%endrep" -> new AsmRepeatNode(opening, opening.arguments(), body, closing);
                case "%endmacro" -> new AsmMacroNode(opening, words.get(1).value(),
                        directive(words).equals("%imacro"), words.subList(2, words.size()), body, closing);
                default -> throw new AssertionError(end);
            };
        }
    }

    private List<AsmSourceNode> current() {
        return stack.isEmpty() ? root : stack.peek().body;
    }

    private static String directive(final List<AsmSourceToken> words) {
        return !words.isEmpty() && words.getFirst().kind() == DIRECTIVE
                ? words.getFirst().value().toLowerCase(Locale.ROOT) : "";
    }

    private static boolean named(final List<AsmSourceToken> words) {
        return words.size() > 1 && words.get(1).kind() == IDENTIFIER;
    }

    List<AsmSourceNode> parse(final List<AsmSourceLine> lines) {
        // Calls are syntactic candidates, even in forward references and inactive branches.
        for (final var line : lines) {
            final var words = line.content();
            if (named(words)) {
                switch (directive(words)) {
                    case "%macro" -> macros.add(words.get(1).value());
                    case "%imacro" -> insensitive.add(words.get(1).value());
                }
            }
        }
        for (final var line : lines)
            parseLine(line);
        // Keep incomplete blocks editable, without manufacturing closing directives.
        while (!stack.isEmpty()) {
            final var block = stack.pop();
            for (final var branch : block.branches) {
                current().add(new AsmRawLineNode(branch.line()));
                current().addAll(branch.body());
            }
            current().add(new AsmRawLineNode(block.header));
            current().addAll(block.body);
        }
        return List.copyOf(root);
    }

    private void parseLine(final AsmSourceLine line) {
        final var words = line.content();
        final var key = directive(words);
        if (!stack.isEmpty() && key.equals(stack.peek().end)) {
            final var block = stack.pop();
            current().add(block.close(line));
        } else if (CONDITIONS.contains(key)) {
            stack.push(new Block(line, "%endif"));
        } else if ((key.equals("%else") || key.startsWith("%elif") && CONDITIONS.contains("%" + key.substring(3)))
                && !stack.isEmpty() && stack.peek().end.equals("%endif")) {
            stack.peek().branch(line);
        } else if (key.equals("%rep")) {
            stack.push(new Block(line, "%endrep"));
        } else if ((key.equals("%macro") || key.equals("%imacro")) && named(words)) {
            stack.push(new Block(line, "%endmacro"));
        } else if (key.equals("%include")) {
            current().add(new AsmIncludeNode(line, line.arguments()));
        } else if (named(words) && !key.isEmpty()) {
            final var name = words.get(1).value();
            final var rest = words.subList(2, words.size());
            current().add(switch (key) {
                case "%define", "%idefine" -> new AsmDefineNode(line, name, key.equals("%idefine"), rest);
                case "%undef" -> new AsmUndefNode(line, name);
                case "%assign" -> new AsmAssignNode(line, name, rest);
                default -> new AsmRawLineNode(line);
            });
        } else {
            current().add(callOrRaw(line, words));
        }
    }

    private AsmSourceNode callOrRaw(final AsmSourceLine line, final List<AsmSourceToken> words) {
        final int index = words.size() >= 2 && words.get(1).value().equals(":") ? 2 : 0;
        if (index >= words.size() || words.get(index).kind() != IDENTIFIER)
            return new AsmRawLineNode(line);
        final var name = words.get(index).value();
        if (!macros.contains(name) && !insensitive.contains(name))
            return new AsmRawLineNode(line);
        final var args = new ArrayList<List<AsmSourceToken>>();
        int depth = 0;
        int start = index + 1;
        for (int i = start; i < words.size(); i++) {
            switch (words.get(i).value()) {
                case "{", "(", "[" -> depth++;
                case "}", ")", "]" -> depth = Math.max(0, depth - 1);
                case "," -> {
                    if (depth == 0) {
                        args.add(words.subList(start, i));
                        start = i + 1;
                    }
                }
            }
        }
        if (start < words.size() || !args.isEmpty())
            args.add(words.subList(start, words.size()));
        return new AsmMacroCallNode(line, name, args);
    }
}

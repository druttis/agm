package org.dru.agm.asm.source;

import org.dru.agm.asm.source.AsmExpansion.*;
import org.dru.agm.asm.source.AsmPreprocessorException.Kind;

import java.io.IOException;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.source.AsmSourceToken.Kind.*;

/** A fresh visitor owns all mutable preprocessing state for one translation unit. */
public final class AsmPreprocessorVisitor implements AsmSourceVisitor<Void> {
    public record Options(Map<String, String> definitions, List<Path> includePaths, Charset fallback,
                          int maxDepth, long maxExpansion) {
        public Options {
            definitions = Map.copyOf(definitions);
            includePaths = List.copyOf(includePaths);
            Objects.requireNonNull(fallback);
            if (maxDepth < 1 || maxExpansion < 1)
                throw new IllegalArgumentException("Expected positive expansion limits");
        }

        public Options(final Map<String, String> definitions, final List<Path> includePaths) {
            this(definitions, includePaths, StandardCharsets.UTF_8, 64, 4_000_000);
        }
    }

    private record Definition(List<String> formals, List<Token> replacement, AsmSourceSpan span) {}
    private record Macro(AsmMacroNode node, int minimum, int maximum, List<List<Token>> defaults) {}
    private record Call(int id, List<List<Token>> arguments) {}

    private final Options options;
    private final List<Path> directories = new ArrayList<>();
    private final Map<Path, AsmSourceFile> includes = new HashMap<>();
    private final Map<String, Definition> definitions = new HashMap<>();
    private final Map<String, Definition> insensitive = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final Map<String, Macro> macros = new HashMap<>();
    private final Map<String, Macro> insensitiveMacros = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    private final List<Line> output = new ArrayList<>();
    private final List<Frame> trace = new ArrayList<>();
    private Call call;
    private int serial;
    private int depth;
    private long remaining;
    private AsmSourceSpan location;

    private AsmPreprocessorVisitor(final AsmSourceFile source, final Options options) {
        this.options = options;
        remaining = options.maxExpansion();
        directories.add(source.path().toAbsolutePath().getParent());
        directories.addAll(options.includePaths());
        includes.put(source.path().toAbsolutePath().normalize(), source);
        for (final var entry : options.definitions().entrySet()) {
            final var path = Path.of("__defines__.asm");
            final var line = "%define " + entry.getKey() + " " + entry.getValue();
            final var nodes = AsmSourceFile.parse(path, line).nodes();
            if (nodes.size() != 1 || !(nodes.getFirst() instanceof AsmDefineNode def)
                    || !def.name().equals(entry.getKey()))
                throw new IllegalArgumentException("Invalid predefined name or value: " + entry.getKey());
            visitAll(nodes, null);
        }
    }

    public static AsmExpansion preprocess(final AsmSourceFile source) {
        return preprocess(source, new Options(Map.of(), List.of()));
    }

    public static AsmExpansion preprocess(final AsmSourceFile source, final Options options) {
        return process(source, options).expansion();
    }

    record Unit(AsmExpansion expansion, Map<Path, AsmSourceFile> files) {}

    static Unit process(final AsmSourceFile source, final Options options) {
        final var visitor = new AsmPreprocessorVisitor(source, options);
        source.accept(visitor, null);
        return new Unit(new AsmExpansion(visitor.output), Map.copyOf(visitor.includes));
    }

    private AsmPreprocessorException error(final Kind kind, final String message) {
        return new AsmPreprocessorException(kind, location, trace, message);
    }

    private void charge(final long amount) {
        if (amount > remaining)
            throw error(Kind.LIMIT, "Expansion budget exceeded (" + options.maxExpansion() + ")");
        remaining -= amount;
    }

    private void checkDepth(final int level) {
        if (level > options.maxDepth())
            throw error(Kind.LIMIT, "Expansion depth exceeded (" + options.maxDepth() + ")");
    }

    @Override
    public void visitAll(final Iterable<AsmSourceNode> nodes, final Void context) {
        for (final var node : nodes) {
            location = node.line().span();
            charge(1);
            try {
                node.accept(this, context);
            } catch (final AsmPreprocessorException e) {
                throw e;
            } catch (final UnsupportedOperationException e) {
                throw error(Kind.UNSUPPORTED, e.getMessage());
            } catch (final IllegalArgumentException | ArithmeticException e) {
                throw error(Kind.SYNTAX, e.getMessage());
            }
        }
    }

    private void enter(final List<AsmSourceNode> nodes, final Frame frame) {
        final var previous = location;
        checkDepth(++depth);
        if (frame != null)
            trace.add(frame);
        visitAll(nodes, null);
        if (frame != null)
            trace.removeLast();
        depth--;
        location = previous;
    }

    private static List<Token> words(final List<AsmSourceToken> tokens) {
        return tokens.stream().map(Token::from).toList();
    }

    private static List<Token> integer(final long value, final AsmSourceSpan span) {
        final var text = Long.toString(value);
        return value < 0 ? List.of(new Token(OPERATOR, "-", span), new Token(NUMBER, text.substring(1), span))
                : List.of(new Token(NUMBER, text, span));
    }

    private Token join(final Token left, final Token right) {
        charge((long) left.value().length() + right.value().length());
        final var lines = new AsmSourceLexer(location.file(), left.value() + right.value()).scan();
        if (lines.size() != 1 || lines.getFirst().content().size() != 1)
            throw error(Kind.UNSUPPORTED, "Concatenation must produce one token");
        final var token = lines.getFirst().content().getFirst();
        return new Token(token.kind(), token.value(), left.origin());
    }

    private List<Token> parameters(final List<Token> tokens) {
        final var result = new ArrayList<Token>();
        Token previous = null;
        for (final var token : tokens) {
            final var text = token.value();
            final List<Token> replacement;
            if (token.kind() == PARAMETER) {
                if (call == null)
                    throw error(Kind.SYNTAX, "Macro parameter outside a macro: " + text);
                final var n = text.startsWith("%{") && text.endsWith("}")
                        ? text.substring(2, text.length() - 1) : text.substring(1);
                if (!n.matches("[0-9]+"))
                    throw error(Kind.UNSUPPORTED, "Unsupported parameter " + text);
                final int index = Integer.parseInt(n);
                replacement = index == 0 ? integer(call.arguments.size(), token.origin())
                        : index > call.arguments.size() ? List.of() : call.arguments.get(index - 1);
            } else if (text.startsWith("%%") && token.kind() == IDENTIFIER) {
                if (call == null)
                    throw error(Kind.SYNTAX, "Macro-local label outside a macro");
                replacement = List.of(new Token(IDENTIFIER, "..@" + call.id + "." + text.substring(2), token.origin()));
            } else {
                replacement = List.of(token);
            }
            charge(replacement.size());
            if (!replacement.isEmpty() && !result.isEmpty() && previous != null
                    && previous.origin().end() == token.origin().start()
                    && (previous.kind() == PARAMETER || token.kind() == PARAMETER)
                    && namePart(result.getLast()) && namePart(replacement.getFirst())) {
                result.add(join(result.removeLast(), replacement.getFirst()));
                result.addAll(replacement.subList(1, replacement.size()));
            } else {
                result.addAll(replacement);
            }
            previous = token;
        }
        return result;
    }

    private static boolean namePart(final Token token) {
        return token.kind() == IDENTIFIER || token.kind() == NUMBER;
    }

    private Definition definition(final String name) {
        return definitions.getOrDefault(name, insensitive.get(name));
    }

    private List<Token> expand(final List<Token> tokens, final int level, final List<Frame> uses) {
        checkDepth(level);
        final var out = new ArrayList<Token>();
        for (int i = 0; i < tokens.size(); i++) {
            final var token = tokens.get(i);
            final var def = token.kind() == IDENTIFIER ? definition(token.value()) : null;
            charge(1);
            if (def == null) {
                final var value = token.value();
                if (token.kind() == DIRECTIVE || token.kind() == PARAMETER || value.startsWith("%$")
                        || value.equals("%!") || value.startsWith("__?") && value.endsWith("?__")
                        || value.equals("%") && i + 1 < tokens.size() && tokens.get(i + 1).value().equals("["))
                    throw new AsmPreprocessorException(Kind.UNSUPPORTED, token.origin(), trace,
                            "Unsupported preprocessor token " + value);
                out.add(token);
                continue;
            }
            var body = def.replacement;
            if (def.formals != null) {
                if (i + 1 == tokens.size() || !tokens.get(i + 1).value().equals("(")) {
                    out.add(token);
                    continue;
                }
                final int end = AsmMacroArguments.closing(tokens, i + 1);
                final var args = AsmMacroArguments.split(tokens.subList(i + 2, end));
                if (args.size() != def.formals.size())
                    throw error(Kind.SYNTAX, "Wrong argument count for " + token.value());
                final var replaced = new ArrayList<Token>();
                for (final var word : body) {
                    final int index = def.formals.indexOf(word.value());
                    final var part = index < 0 ? List.of(word) : args.get(index);
                    charge(part.size());
                    replaced.addAll(part);
                }
                body = replaced;
                i = end;
            }
            uses.add(new Frame(AsmExpansion.Kind.DEFINE, def.span, token.origin()));
            out.addAll(expand(body, level + 1, uses));
        }
        if (out.stream().noneMatch(t -> t.value().equals("%+")))
            return out;
        final var joined = new ArrayList<Token>();
        for (int i = 0; i < out.size(); i++) {
            if (!out.get(i).value().equals("%+")) {
                joined.add(out.get(i));
            } else {
                if (joined.isEmpty() || ++i == out.size())
                    throw error(Kind.SYNTAX, "Missing operand for %+");
                joined.add(join(joined.removeLast(), out.get(i)));
            }
        }
        return expand(joined, level + 1, uses);
    }

    private List<Token> expanded(final List<AsmSourceToken> tokens) {
        return expand(parameters(words(tokens)), depth, new ArrayList<>());
    }

    private long evaluate(final List<AsmSourceToken> tokens) {
        return evaluateExpanded(expanded(tokens));
    }

    private long evaluateExpanded(final List<Token> tokens) {
        final var values = tokens.stream().map(Token::value).toList();
        try {
            return new AsmPreprocessorExpression(values, options.maxDepth()).evaluate();
        } catch (final IllegalStateException limit) {
            throw error(Kind.LIMIT, limit.getMessage());
        }
    }

    @Override
    public void visitDefineNode(final AsmDefineNode node, final Void context) {
        var body = words(node.replacement());
        List<String> formals = null;
        if (!body.isEmpty() && body.getFirst().value().equals("(")
                && node.line().content().get(1).span().end() == body.getFirst().origin().start()) {
            final int end = AsmMacroArguments.closing(body, 0);
            final var names = new ArrayList<String>();
            for (final var part : AsmMacroArguments.split(body.subList(1, end))) {
                if (part.size() != 1 || part.getFirst().kind() != IDENTIFIER || names.contains(part.getFirst().value()))
                    throw error(Kind.UNSUPPORTED, "Expected distinct macro parameter names");
                names.add(part.getFirst().value());
            }
            formals = List.copyOf(names);
            body = body.subList(end + 1, body.size());
        }
        define(node.name(), node.ignoreCase(), new Definition(formals, parameters(body), node.span()));
    }

    private String localName(final String raw) {
        return call != null && raw.startsWith("%%") ? "..@" + call.id + "." + raw.substring(2) : raw;
    }

    private String comparable(final Token token) {
        final var value = token.value();
        if (token.kind() == STRING && value.startsWith("`") && value.contains("\\"))
            throw error(Kind.UNSUPPORTED, "Escaped strings in token comparisons");
        return token.kind() == STRING ? value.substring(1, value.length() - 1) : value;
    }

    private void define(final String raw, final boolean ignoreCase, final Definition def) {
        final var name = localName(raw);
        definitions.remove(name);
        insensitive.remove(name);
        (ignoreCase ? insensitive : definitions).put(name, def);
    }

    @Override
    public void visitUndefNode(final AsmUndefNode node, final Void context) {
        definitions.remove(localName(node.name()));
        insensitive.remove(localName(node.name()));
    }

    @Override
    public void visitAssignNode(final AsmAssignNode node, final Void context) {
        define(node.name(), false, new Definition(null, integer(evaluate(node.expression()), node.span()), node.span()));
    }

    @Override
    public void visitConditionalNode(final AsmConditionalNode node, final Void context) {
        for (final var branch : node.branches()) {
            location = branch.line().span();
            final var key = branch.directive().toLowerCase(Locale.ROOT);
            final var args = branch.condition();
            final boolean active = switch (key) {
                case "%else" -> true;
                case "%if", "%elif" -> evaluate(args) != 0;
                case "%ifidn", "%ifnidn", "%ifidni", "%ifnidni",
                     "%elifidn", "%elifnidn", "%elifidni", "%elifnidni" -> {
                    final var tokens = expanded(args);
                    int comma = 0;
                    while (comma < tokens.size() && !tokens.get(comma).value().equals(",")) comma++;
                    if (comma == tokens.size()) throw error(Kind.SYNTAX, "Expected comma after " + key);
                    boolean equal = comma > 0 && tokens.size() == 2 * comma + 1;
                    for (int i = 0; equal && i < comma; i++) {
                        final var left = tokens.get(i);
                        final var right = tokens.get(comma + 1 + i);
                        equal = left.kind() == right.kind() && (key.endsWith("i")
                                ? comparable(left).equalsIgnoreCase(comparable(right))
                                : comparable(left).equals(comparable(right)));
                    }
                    yield key.contains("nidn") != equal;
                }
                case "%ifdef", "%ifndef", "%elifdef", "%elifndef" -> {
                    final var name = parameters(words(args));
                    if (name.size() != 1 || name.getFirst().kind() != IDENTIFIER)
                        throw error(Kind.UNSUPPORTED, "Expected one identifier after " + key);
                    final boolean defined = definition(name.getFirst().value()) != null;
                    yield key.endsWith("ndef") != defined;
                }
                default -> throw error(Kind.UNSUPPORTED, "Unsupported condition " + key);
            };
            if (active) {
                enter(branch.body(), null);
                return;
            }
        }
    }

    @Override
    public void visitIncludeNode(final AsmIncludeNode node, final Void context) {
        final var path = expanded(node.path());
        if (path.size() != 1 || path.getFirst().kind() != STRING)
            throw error(Kind.UNSUPPORTED, "Expected one quoted include path");
        final var literal = path.getFirst().value();
        if (literal.length() < 3 || literal.charAt(0) != literal.charAt(literal.length() - 1))
            throw error(Kind.SYNTAX, "Invalid include path");
        final var name = literal.substring(1, literal.length() - 1);
        if (literal.charAt(0) == '`' && name.contains("\\"))
            throw error(Kind.UNSUPPORTED, "Escaped include paths are unsupported");
        checkDepth(depth + 1);
        for (final var dir : directories) {
            final var file = dir.resolve(name).toAbsolutePath().normalize();
            try {
                var source = includes.get(file);
                if (source == null) {
                    if (!Files.isRegularFile(file))
                        continue;
                    source = AsmSourceFile.read(file, options.fallback());
                    includes.put(file, source);
                }
                final var span = new AsmSourceSpan(file, 1, 1, 0, source.text().length());
                enter(source.nodes(), new Frame(AsmExpansion.Kind.INCLUDE, span, node.span()));
                return;
            } catch (final IOException failure) {
                final var problem = error(Kind.INCLUDE, "Cannot read " + file + ": " + failure.getMessage());
                problem.initCause(failure);
                throw problem;
            }
        }
        throw error(Kind.INCLUDE, "Include file not found: " + name);
    }

    private int count(final Token token) {
        final var value = token.value().replaceFirst("(?i)[.]nolist$", "");
        if (!value.matches("[0-9]{1,9}")) throw error(Kind.SYNTAX, "Invalid macro count " + token.value());
        return Integer.parseInt(value);
    }

    @Override
    public void visitMacroNode(final AsmMacroNode node, final Void context) {
        final var signature = words(node.parameters());
        if (signature.isEmpty())
            throw error(Kind.SYNTAX, "Missing parameter count for " + node.name());
        final int min = count(signature.getFirst());
        int max = min;
        int offset = 1;
        if (signature.size() >= 3 && signature.get(1).value().equals("-")) {
            final var upper = signature.get(2).value();
            max = upper.equals("*") ? Integer.MAX_VALUE : count(signature.get(2));
            offset = 3;
        }
        if (offset < signature.size() && signature.get(offset).value().equalsIgnoreCase(".nolist")) offset++;
        if (max < min || min < 0)
            throw error(Kind.SYNTAX, "Invalid parameter range for " + node.name());
        if (offset < signature.size() && signature.get(offset).value().equals("+"))
            throw error(Kind.UNSUPPORTED, "Greedy macro parameters are unsupported");
        final var defaults = AsmMacroArguments.split(signature.subList(offset, signature.size()));
        if (defaults.size() > max - min)
            throw error(Kind.UNSUPPORTED, "Unsupported macro signature for " + node.name());
        final var registry = node.ignoreCase() ? insensitiveMacros : macros;
        if (macros.containsKey(node.name()) || insensitiveMacros.containsKey(node.name())
                || node.ignoreCase() && macros.keySet().stream().anyMatch(node.name()::equalsIgnoreCase))
            throw error(Kind.UNSUPPORTED, "Overloaded macro " + node.name());
        registry.put(node.name(), new Macro(node, min, max, defaults));
    }

    @Override
    public void visitRepeatNode(final AsmRepeatNode node, final Void context) {
        final long count = evaluate(node.count());
        if (count <= 0)
            return;
        charge(count);
        final var frame = new Frame(AsmExpansion.Kind.REPEAT, node.span(), node.line().span());
        for (long i = 0; i < count; i++)
            enter(node.body(), frame);
    }

    @Override
    public void visitLine(final AsmSourceLine line, final Void context) {
        final var uses = new ArrayList<Frame>();
        final var content = words(line.content());
        if (!content.isEmpty() && content.getFirst().value().equalsIgnoreCase("%rotate")) {
            if (call == null) throw error(Kind.UNSUPPORTED, "%rotate outside a macro");
            if (call.arguments.isEmpty()) throw error(Kind.SYNTAX, "%rotate requires macro arguments");
            final long count = evaluateExpanded(expand(parameters(content.subList(1, content.size())), depth, uses));
            Collections.rotate(call.arguments, -Math.floorMod(count, call.arguments.size()));
            return;
        }
        final var tokens = expand(parameters(content), depth, uses);
        if (tokens.isEmpty())
            return;
        final boolean label = tokens.size() >= 2 && tokens.get(1).value().equals(":");
        final int index = label ? 2 : 0;
        final var name = index < tokens.size() ? tokens.get(index).value() : "";
        final var macro = macros.getOrDefault(name, insensitiveMacros.get(name));
        final int originalSize = trace.size();
        trace.addAll(uses);
        if (macro == null) {
            emit(tokens, line.span());
        } else {
            if (label)
                emit(tokens.subList(0, 2), line.span());
            final var args = new ArrayList<>(AsmMacroArguments.split(tokens.subList(index + 1, tokens.size())));
            if (args.size() < macro.minimum || args.size() > macro.maximum)
                throw error(Kind.SYNTAX, "Wrong argument count for " + name);
            for (int i = args.size() - macro.minimum; i < macro.defaults.size(); i++)
                args.add(macro.defaults.get(i));
            final var previous = call;
            call = new Call(serial++, args);
            enter(macro.node.body(), new Frame(AsmExpansion.Kind.MACRO, macro.node.span(), line.span()));
            call = previous;
        }
        trace.subList(originalSize, trace.size()).clear();
    }

    private void emit(final List<Token> tokens, final AsmSourceSpan span) {
        for (final var token : tokens)
            charge(1L + token.value().length());
        charge(trace.size());
        // A macro argument and its definition can come from differently encoded files.
        output.add(new Line(tokens.stream().map(this::withSourceEncoding).toList(), span, trace));
    }

    private Token withSourceEncoding(final Token token) {
        if (token.kind() != STRING) return token;
        final var file = includes.get(token.origin().file().toAbsolutePath().normalize());
        return file == null ? token : new Token(token.kind(), token.value(), token.origin(), file.charset());
    }
}

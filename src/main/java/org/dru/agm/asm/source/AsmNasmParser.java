package org.dru.agm.asm.source;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.source.AsmExpansion.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.module.AsmSection.*;
import static org.dru.agm.asm.module.AsmSectionFlag.*;

/** Resolves declarations before translating operands. One target applies to the whole module. */
public final class AsmNasmParser {
    /** Canonical label names. A null end denotes the end of this section. */
    public record FunctionRange(String entry, String endExclusive) {
        public FunctionRange {
            Objects.requireNonNull(entry);
        }
    }

    public record Result(AsmProgramNode program, Map<AsmNode, Line> origins) {
        public Result {
            origins = Map.copyOf(origins);
        }

        public AsmProgramNode requireFunctions() {
            for (final var section : program.sections())
                if (section.section().flags().contains(EXECUTE))
                    for (final var node : section.children())
                        if (!(node instanceof AsmFunctionNode))
                            throw new IllegalStateException("Missing function boundaries at " + origins.get(node).origin());
            return program;
        }
    }

    public static final class ParseException extends IllegalArgumentException {
        private final Line line;

        private ParseException(final Line line, final RuntimeException cause) {
            super(line.origin().file() + ":" + line.origin().line() + ":" + line.origin().column()
                    + ": " + cause.getMessage() + " (" + line.text() + ")"
                    + (line.trace().isEmpty() ? "" : " " + line.trace()), cause);
            this.line = line;
        }

        public Line line() {
            return line;
        }
    }

    private record Row(Line line, String label, String scope, boolean relative, List<Token> tokens) {}
    private final Map<String, AsmSection> sections = new LinkedHashMap<>();
    private final Map<AsmSection, Line> sectionOrigins = new HashMap<>();
    private final Map<AsmSection, List<Row>> rows = new LinkedHashMap<>();
    private final Map<String, Line> declarations = new LinkedHashMap<>();
    private final Map<String, AsmBinding> bindings = new HashMap<>();
    private final Map<String, AsmSymbolKind> kinds = new HashMap<>();
    private final Map<String, AsmSymbol> symbols = new LinkedHashMap<>();
    private final Map<String, FunctionRange> ranges = new HashMap<>();
    private final Map<AsmNode, Line> origins = new IdentityHashMap<>();
    private final AsmTarget target;
    private AsmSection section = TEXT;
    private Line current;
    private String scope;
    private boolean relative;
    private OptionalLong origin = OptionalLong.empty();
    private final Map<String, AsmLabelNode.Position> positions = new HashMap<>();

    private AsmNasmParser(final AsmTarget target, final List<FunctionRange> functions) {
        this.target = Objects.requireNonNull(target);
        for (final var range : functions)
            if (ranges.put(range.entry(), range) != null)
                throw new IllegalArgumentException("Duplicate function " + range.entry());
    }

    public static Result parse(final AsmExpansion expansion, final AsmTarget target) {
        return parse(expansion, target, List.of());
    }

    public static Result parse(final AsmExpansion expansion, final AsmTarget target, final List<FunctionRange> functions) {
        final var parser = new AsmNasmParser(target, functions);
        try {
            return parser.build(expansion);
        } catch (final RuntimeException failure) {
            if (parser.current == null) throw failure;
            throw new ParseException(parser.current, failure);
        }
    }

    private final Map<String, Long> constants = new LinkedHashMap<>();
    private final Map<String, Line> equations = new LinkedHashMap<>();
    private final Set<String> branchTargets = new HashSet<>();
    private final Set<String> resolving = new HashSet<>();
    private String structure;
    private long offset;

    private void define(final String name, final long value) {
        if (declarations.containsKey(name) || equations.containsKey(name) && !resolving.contains(name)
                || constants.putIfAbsent(name, value) != null)
            throw new IllegalArgumentException("Duplicate symbol " + name);
    }

    private void resolveConstant(final String name) {
        if (constants.containsKey(name)) return;
        final var equation = equations.get(name);
        if (equation == null) return;
        if (!resolving.add(name)) throw new IllegalArgumentException("Cyclic EQU " + name);
        if (resolving.size() > 128) throw new IllegalArgumentException("EQU nesting limit exceeded");
        final var previous = current;
        current = equation;
        define(name, AsmNasmOperands.number(substitute(equation.tokens().subList(2, equation.tokens().size()))));
        current = previous;
        resolving.remove(name);
    }

    private List<Token> substitute(final List<Token> input) {
        final var result = new ArrayList<Token>();
        for (final var token : input) {
            if (token.kind() == AsmSourceToken.Kind.IDENTIFIER) resolveConstant(token.value());
            final var value = constants.get(token.value());
            result.add(value == null ? token : new Token(AsmSourceToken.Kind.NUMBER,
                    Long.toUnsignedString(value), token.origin()));
        }
        return result;
    }

    private void statement(final List<Token> tokens) {
        final var name = tokens.getFirst().value();
        if (structure == null && name.equalsIgnoreCase("struc")) {
            if (tokens.size() != 2) throw new IllegalArgumentException("Expected STRUC name");
            structure = canonical(tokens.get(1).value(), null);
            offset = 0;
            define(structure, 0);
            return;
        }
        if (structure != null) {
            if (name.equalsIgnoreCase("endstruc") && tokens.size() == 1) {
                define(structure + "_size", offset);
                structure = null;
                // NASM ENDSTRUC restores the current section, including the implicit .text.
                sections.putIfAbsent(section.name(), section);
                sectionOrigins.putIfAbsent(section, current);
                rows.computeIfAbsent(section, _ -> new ArrayList<>());
                return;
            }
            int start = 0;
            if (name.startsWith(".")) {
                define(canonical(name, structure), offset);
                start = tokens.size() > 1 && tokens.get(1).value().equals(":") ? 2 : 1;
                if (start == tokens.size()) return;
            }
            final var directive = tokens.get(start).value().toLowerCase(Locale.ROOT);
            if (!directive.matches("res[bwdqto]"))
                throw new IllegalArgumentException("Expected reservation or ENDSTRUC in " + structure);
            final long count = AsmNasmOperands.number(substitute(tokens.subList(start + 1, tokens.size())));
            if (count < 0) throw new IllegalArgumentException("Negative field size");
            offset = Math.addExact(offset, Math.multiplyExact(count, AsmNasmOperands.width(directive).bytes()));
            return;
        }
        if (tokens.size() >= 2 && tokens.get(1).value().equalsIgnoreCase("equ")) {
            final var key = canonical(name, scope);
            if (tokens.size() >= 3 && Set.of("$", "$$").contains(tokens.get(2).value())) {
                if (tokens.size() > 3 && !Set.of("+", "-").contains(tokens.get(3).value()))
                    throw new IllegalArgumentException("Expected constant offset after position");
                if (ranges.containsKey(key) || positions.containsKey(key) || kinds.containsKey(key)
                        || equations.containsKey(key) || constants.containsKey(key))
                    throw new IllegalArgumentException("Invalid positional EQU " + key);
                final long addend = tokens.size() == 3 ? 0 :
                        AsmNasmOperands.number(substitute(tokens.subList(3, tokens.size())));
                positions.put(key, new AsmLabelNode.Position(tokens.get(2).value().equals("$$"), addend));
                declarations.putIfAbsent(key, current);
                kinds.put(key, AsmSymbolKind.LABEL);
                sections.putIfAbsent(section.name(), section);
                sectionOrigins.putIfAbsent(section, current);
                rows.computeIfAbsent(section, _ -> new ArrayList<>()).add(new Row(current, key, scope, relative, List.of()));
                return;
            }
            if (equations.putIfAbsent(key, current) != null || constants.containsKey(key))
                throw new IllegalArgumentException("Duplicate EQU " + key);
            return;
        }
        collect(tokens);
    }

    private Result build(final AsmExpansion expansion) {
        for (final var line : expansion.lines()) {
            final var words = line.tokens();
            final int start = !words.isEmpty() && words.getFirst().value().matches("(?i)a(16|32|64)") ? 1 : 0;
            if (words.size() >= start + 2 && words.get(start).value().matches("(?i)j[a-z]+|call|loop(e|ne|z|nz)?"))
                branchTargets.add(words.getLast().value());
        }
        Line repeat = null;
        for (final var line : expansion.lines()) {
            current = line;
            if (line.tokens().isEmpty()) continue;
            if (repeat != null) {
                if (line.tokens().size() != 1 || !line.tokens().getFirst().value().matches("(?i)(movs|lods|stos|cmps|scas|ins|outs)[bwdq]"))
                    throw new IllegalArgumentException("Expected string operation after REP");
                statement(List.of(repeat.tokens().getFirst(), line.tokens().getFirst()));
                repeat = null;
            } else if (line.tokens().size() == 1 && line.tokens().getFirst().value().matches("(?i)rep(e|z|ne|nz)?")) {
                repeat = line;
            } else statement(line.tokens());
        }
        if (repeat != null) throw new IllegalArgumentException("Missing operation after REP");
        if (structure != null) throw new IllegalArgumentException("Missing ENDSTRUC for " + structure);
        for (final var key : equations.keySet()) {
            current = equations.get(key);
            resolveConstant(key);
        }
        for (final var entry : declarations.entrySet()) {
            current = entry.getValue();
            final var name = entry.getKey();
            if (constants.containsKey(name)) throw new IllegalArgumentException("Duplicate symbol " + name);
            final var binding = bindings.getOrDefault(name, AsmBinding.LOCAL);
            if ((binding == AsmBinding.EXTERN) == kinds.containsKey(name))
                throw new IllegalArgumentException("Missing or conflicting definition of " + name);
            symbols.put(name, new AsmSymbol(name, binding, kinds.getOrDefault(name, AsmSymbolKind.LABEL)));
        }
        final var output = new ArrayList<AsmSectionNode>();
        for (final var entry : rows.entrySet()) {
            section = entry.getKey();
            final var nodes = new ArrayList<AsmNode>();
            for (final var row : entry.getValue()) {
                current = row.line();
                if (row.label() != null)
                    nodes.add(located(new AsmLabelNode(symbols.get(row.label()), positions.get(row.label()))));
                if (!row.tokens().isEmpty()) {
                    final var node = new AsmNasmOperands(target, symbols, row.scope(), row.relative())
                            .statement(substitute(row.tokens()), section);
                    if (node == null) continue; // TIMES 0
                    if (node instanceof AsmInstructionNode && !section.flags().contains(EXECUTE)
                            || node instanceof AsmReserveNode && !section.flags().contains(UNINITIALIZED)
                            || (node instanceof AsmDataNode || node instanceof AsmTimesNode) && !section.flags().contains(INITIALIZED))
                        throw new IllegalArgumentException("Invalid statement in " + section.name());
                    nodes.add(located(node));
                }
            }
            final var children = group(nodes);
            current = sectionOrigins.get(section);
            output.add(located(new AsmSectionNode(section, children)));
        }
        if (!ranges.isEmpty()) throw new IllegalArgumentException("Unknown function entries " + ranges.keySet());
        final var program = new AsmProgramNode(target, new AsmSymbolTable(new ArrayList<>(symbols.values()), List.of(), constants), output, origin);
        AsmValidationVisitor.validate(program);
        return new Result(program, origins);
    }

    private <N extends AsmNode> N located(final N node) {
        origins.put(node, current);
        return node;
    }

    private List<AsmNode> group(final List<AsmNode> nodes) {
        final var result = new ArrayList<AsmNode>();
        for (int i = 0; i < nodes.size();) {
            final var node = nodes.get(i++);
            if (!(node instanceof AsmLabelNode label) || !ranges.containsKey(label.symbol().name())) {
                result.add(node);
                continue;
            }
            current = origins.remove(node);
            final var end = ranges.remove(label.symbol().name()).endExclusive();
            final int start = i;
            while (i < nodes.size()) {
                if (nodes.get(i) instanceof AsmLabelNode next) {
                    if (next.symbol().name().equals(end)) break;
                    if (ranges.containsKey(next.symbol().name()))
                        throw new IllegalArgumentException("Overlapping functions");
                }
                i++;
            }
            if (!section.flags().contains(EXECUTE) || end != null && i == nodes.size())
                throw new IllegalArgumentException("Invalid function range for " + label.symbol().name());
            result.add(located(new AsmFunctionNode(label.symbol(), located(new AsmBlockNode(nodes.subList(start, i))))));
        }
        return result;
    }

    static String canonical(final String raw, final String scope) {
        final var name = raw.startsWith("$") ? raw.substring(1) : raw;
        if (!name.matches("[a-zA-Z_?.][a-zA-Z0-9_.$#@?]*") || name.startsWith("..") && !name.startsWith("..@"))
            throw new IllegalArgumentException("Invalid symbol " + raw);
        if (!name.startsWith(".") || name.startsWith("..@")) return name;
        if (scope == null) throw new IllegalArgumentException("Unscoped label " + name);
        return scope + name;
    }

    private void collect(final List<Token> input) {
        var tokens = input;
        if (tokens.getFirst().value().equals("[") && tokens.getLast().value().equals("]") && tokens.size() > 2)
            tokens = tokens.subList(1, tokens.size() - 1);
        final var head = tokens.getFirst().value().toLowerCase(Locale.ROOT);
        final var args = tokens.subList(1, tokens.size());
        switch (head) {
            case "org" -> {
                if (origin.isPresent()) throw new IllegalArgumentException("Duplicate ORG");
                origin = OptionalLong.of(AsmNasmOperands.number(substitute(args)));
            }
            case "bits" -> {
                if (AsmNasmOperands.number(args) != target.mode().defaultAddressSize().bits())
                    throw new IllegalArgumentException("BITS conflicts with " + target.mode());
            }
            case "default" -> {
                if (args.size() != 1 || !Set.of("rel", "abs").contains(args.getFirst().value().toLowerCase(Locale.ROOT)))
                    throw new IllegalArgumentException("Expected DEFAULT REL or ABS");
                relative = args.getFirst().value().equalsIgnoreCase("rel");
            }
            case "section", "segment" -> select(args);
            case "extern", "global" -> {
                if (args.isEmpty()) throw new IllegalArgumentException("Missing declaration");
                final var binding = head.equals("extern") ? AsmBinding.EXTERN : AsmBinding.GLOBAL;
                for (final var arg : AsmMacroArguments.split(args)) {
                    if (arg.size() != 1) throw new IllegalArgumentException("Expected symbol");
                    final var name = canonical(arg.getFirst().value(), scope);
                    declarations.putIfAbsent(name, current);
                    if (bindings.putIfAbsent(name, binding) != null && bindings.get(name) != binding)
                        throw new IllegalArgumentException("Conflicting binding " + name);
                }
            }
            default -> {
                String label = null;
                final boolean colon = !args.isEmpty() && args.getFirst().value().equals(":");
                final boolean bareLabel = args.isEmpty() && !AsmNasmOperands.mnemonic(head)
                        && (!section.flags().contains(EXECUTE) || branchTargets.contains(tokens.getFirst().value()));
                final boolean dataLabel = !args.isEmpty() && (AsmNasmOperands.storage(args.getFirst().value())
                        || args.getFirst().value().equalsIgnoreCase("times"));
                if (colon || bareLabel || dataLabel) {
                    label = canonical(tokens.getFirst().value(), scope);
                    if (!head.startsWith(".") && !head.startsWith("$."))
                        scope = label;
                    tokens = args.subList(colon ? 1 : 0, args.size());
                    declarations.putIfAbsent(label, current);
                    final boolean data = !section.flags().contains(EXECUTE)
                            || !tokens.isEmpty() && AsmNasmOperands.storage(tokens.getFirst().value());
                    if (kinds.put(label, ranges.containsKey(label) ? AsmSymbolKind.FUNCTION :
                            data ? AsmSymbolKind.DATA : AsmSymbolKind.LABEL) != null)
                        throw new IllegalArgumentException("Duplicate label " + label);
                }
                sections.putIfAbsent(section.name(), section);
                sectionOrigins.putIfAbsent(section, current);
                rows.computeIfAbsent(section, _ -> new ArrayList<>()).add(new Row(current, label, scope, relative, tokens));
            }
        }
    }

    private void select(final List<Token> tokens) {
        var input = tokens;
        final int suffix = tokens.size() - 5;
        if (suffix > 0 && tokens.get(suffix).value().equalsIgnoreCase("public")
                && tokens.get(suffix + 1).value().equalsIgnoreCase("use" + target.mode().defaultAddressSize().bits())
                && tokens.get(suffix + 2).value().equalsIgnoreCase("class")
                && tokens.get(suffix + 3).value().equals("=")
                && switch (tokens.getFirst().value()) {
                    case ".rdata" -> tokens.getLast().value().equalsIgnoreCase("const");
                    case ".text" -> tokens.getLast().value().equalsIgnoreCase("code");
                    default -> false;
                }) input = tokens.subList(0, suffix);
        final int end = input.size();
        final boolean aligned = end >= 4 && input.get(end - 3).value().equalsIgnoreCase("align")
                && input.get(end - 2).value().equals("=");
        final var args = aligned ? input.subList(0, end - 3) : input;
        if (args.isEmpty() || args.size() > 2) throw new IllegalArgumentException("Expected section name and optional type");
        final var name = args.getFirst().value();
        final var standard = switch (name) {
            case ".text" -> TEXT;
            case ".data" -> DATA;
            case ".rdata" -> RDATA;
            case ".rodata" -> RODATA;
            case ".bss" -> BSS;
            default -> new AsmSection(name, DATA.flags());
        };
        final var type = args.size() == 1 ? sections.getOrDefault(name, standard) :
                switch (args.getLast().value().toLowerCase(Locale.ROOT)) {
                    case "code" -> TEXT;
                    case "data" -> DATA;
                    case "rdata" -> RDATA;
                    case "bss", "nobits" -> BSS;
                    case "progbits" -> standard;
                    default -> throw new IllegalArgumentException("Unsupported section attribute");
                };
        final int alignment = aligned ? Math.toIntExact(AsmNasmOperands.number(input.subList(end - 1, end)))
                : sections.getOrDefault(name, standard).alignment();
        if (aligned && alignment == 0) throw new IllegalArgumentException("Zero section alignment");
        section = new AsmSection(name, type.flags(), alignment);
        final var previous = sections.get(name);
        if (previous != null && previous.alignment() == 0 && aligned && previous.flags().equals(section.flags())) {
            sections.put(name, section);
            sectionOrigins.put(section, sectionOrigins.remove(previous));
            final var ordered = new LinkedHashMap<>(rows);
            rows.clear();
            ordered.forEach((key, value) -> rows.put(key.equals(previous) ? section : key, value));
        }
        if (!sections.computeIfAbsent(name, _ -> section).equals(section))
            throw new IllegalArgumentException("Conflicting section " + name);
        sectionOrigins.putIfAbsent(section, current);
        rows.computeIfAbsent(section, _ -> new ArrayList<>());
    }
}

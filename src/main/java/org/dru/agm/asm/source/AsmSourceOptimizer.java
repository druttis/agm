package org.dru.agm.asm.source;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.AsmImmediate;
import org.dru.agm.asm.operand.AsmMemory;
import org.dru.agm.asm.operand.AsmSymbolReference;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.x86.*;

import java.util.*;
import java.util.function.UnaryOperator;

import static org.dru.agm.asm.codegen.nasm.AsmNasmWriterVisitor.generate;

/** Source edits are atomic. A partial application of a data-flow rewrite need not be correct. */
public final class AsmSourceOptimizer {
    public enum Output { PRESERVE, EXPANDED }
    public record Edit(AsmSourceSpan span, String replacement) {}
    public record Skip(AsmSourceSpan span, String reason, List<AsmExpansion.Frame> trace) {
        public Skip {
            trace = List.copyOf(trace);
        }
    }

    /** Empty output means that a standalone expansion could not be produced safely. */
    public record Result(Optional<AsmSourceFile> file, List<Edit> edits, List<Skip> skipped) {
        public Result {
            edits = List.copyOf(edits);
            skipped = List.copyOf(skipped);
        }
    }

    private final AsmSourceFile source;
    private final AsmPreprocessorVisitor.Options options;
    private final AsmTarget target;
    private final AsmNasmFormat format;
    private final Output output;
    private final List<Skip> skipped = new ArrayList<>();

    private AsmSourceOptimizer(final AsmSourceFile source, final AsmPreprocessorVisitor.Options options,
                               final AsmTarget target, final AsmNasmFormat format, final Output output) {
        this.source = Objects.requireNonNull(source);
        this.options = Objects.requireNonNull(options);
        this.target = Objects.requireNonNull(target);
        this.format = Objects.requireNonNull(format);
        this.output = Objects.requireNonNull(output);
        if (!format.supports(target.mode())) throw new IllegalArgumentException("Incompatible NASM format");
    }

    public static Result optimize(final AsmSourceFile source, final AsmPreprocessorVisitor.Options options,
                                  final AsmTarget target, final AsmNasmFormat format, final Output output) {
        return optimize(source, options, target, format, output, AsmOptimizer::optimize);
    }

    static Result optimize(final AsmSourceFile source, final AsmPreprocessorVisitor.Options options,
                           final AsmTarget target, final AsmNasmFormat format, final Output output,
                           final UnaryOperator<AsmProgramNode> strategy) {
        final var optimizer = new AsmSourceOptimizer(source, options, target, format, output);
        try {
            return optimizer.run(strategy);
        } catch (final AsmPreprocessorException failure) {
            optimizer.skipped.add(new Skip(failure.span(), failure.getMessage(), failure.trace()));
        } catch (final AsmNasmParser.ParseException failure) {
            optimizer.skip(failure.line(), failure.getMessage());
        }
        return optimizer.unchanged();
    }

    static Result render(final AsmSourceFile source, final AsmPreprocessorVisitor.Options options, final AsmTarget target,
                         final AsmNasmFormat format, final Output output, final AsmNasmParser.Result parsed,
                         final AsmProgramNode candidate) {
        final var writer = new AsmSourceOptimizer(source, options, target, format, output);
        if (output == Output.EXPANDED) return writer.expanded(candidate);
        if (!options.definitions().isEmpty() || source.nodes().stream().anyMatch(n -> !(n instanceof AsmRawLineNode)))
            return writer.unchanged();
        final var changes = new LinkedHashMap<AsmInstructionNode, AsmInstructionNode>();
        if (!map(parsed.program(), candidate, changes)) return writer.unchanged();
        final var edits = writer.edits(parsed, changes);
        return edits.size() == changes.size() ? writer.apply(edits, candidate) : writer.unchanged();
    }

    private Result unchanged() {
        return new Result(output == Output.PRESERVE ? Optional.of(source) : Optional.empty(), List.of(), skipped);
    }

    private void skip(final AsmExpansion.Line line, final String reason) {
        skipped.add(new Skip(line.origin(), reason, line.trace()));
    }

    private AsmNasmParser.Result parse(final AsmSourceFile file) {
        return AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file, options), target);
    }

    private Result run(final UnaryOperator<AsmProgramNode> strategy) {
        final var expansion = AsmPreprocessorVisitor.preprocess(source, options);
        final var parsed = AsmNasmParser.parse(expansion, target);
        final var program = parsed.program();
        if (format == AsmNasmFormat.BIN) {
            for (final var line : expansion.lines()) {
                final var words = line.tokens();
                final int first = words.getFirst().value().equals("[") ? 1 : 0;
                if (first < words.size() && words.get(first).value().equalsIgnoreCase("extern")) {
                    skip(line, "Flat binaries cannot link external symbols");
                    return unchanged();
                }
            }
        }
        final var graph = AsmControlFlow.build(program);
        final boolean indirect = AsmSymbolAnalysisVisitor.analyze(program).indirectControl();
        final var codeSymbols = new HashSet<AsmSymbol>();
        for (final var section : program.sections())
            if (section.section().flags().contains(AsmSectionFlag.EXECUTE))
                for (final var node : section.children())
                    if (node instanceof AsmLabelNode label) codeSymbols.add(label.symbol());
        final boolean observesCode = graph.sites().stream().anyMatch(site -> observesCode(site, codeSymbols));
        if (graph.layoutSensitive() || indirect || observesCode) {
            for (final var site : graph.sites()) {
                final var node = site.node();
                final var flow = site.effects().flow();
                if (observesCode(site, codeSymbols))
                    skip(parsed.origins().get(node), "Code address taken or read as data");
                else if (indirect && (flow == AsmEffects.Flow.CALL || flow == AsmEffects.Flow.JUMP
                        || flow == AsmEffects.Flow.BRANCH) && (node.operands().isEmpty()
                        || !(node.operands().getFirst() instanceof AsmSymbolReference)))
                    skip(parsed.origins().get(node), "Indirect control transfer");
                else skip(parsed.origins().get(node), graph.layoutSensitive() || observesCode
                        ? "Layout-sensitive module" : "Unknown indirect entry");
            }
            if (graph.layoutSensitive())
                for (final var section : program.sections())
                    for (final var node : section.children())
                        if (node instanceof AsmDataNode || node instanceof AsmAlignNode || node instanceof AsmTimesNode)
                            skip(parsed.origins().get(node), "Layout-sensitive module");
            return output == Output.EXPANDED ? expanded(program) : unchanged();
        }

        final var optimized = strategy.apply(program);
        if (output == Output.EXPANDED) return expanded(optimized);
        if (optimized == program) return unchanged();

        final var changes = new LinkedHashMap<AsmInstructionNode, AsmInstructionNode>();
        final boolean shared = !options.definitions().isEmpty()
                || expansion.lines().stream().anyMatch(line -> !line.trace().isEmpty())
                || source.nodes().stream().anyMatch(node -> !(node instanceof AsmRawLineNode));
        if (!shared && map(program, optimized, changes)) {
            final var edits = edits(parsed, changes);
            if (edits.size() == changes.size()) return apply(edits, optimized);
        }

        return independentMoves(parsed, optimized, shared);
    }

    private static boolean observesCode(final AsmControlFlow.Site site, final Set<AsmSymbol> codeSymbols) {
        for (final var operand : site.node().operands())
            if (operand instanceof AsmMemory memory && codeSymbols.contains(memory.symbol())
                    || operand instanceof AsmSymbolReference ref && site.effects().flow() == AsmEffects.Flow.NEXT
                    && codeSymbols.contains(ref.symbol()))
                return true;
        return false;
    }

    // Inspect literal alternatives without expanding directives or opening inactive includes.
    // Combining the branches here is only a syntax check, never a data-flow assumption.
    private boolean registerAlternatives() {
        final var lines = new ArrayList<AsmExpansion.Line>();
        final var pending = new ArrayDeque<>(source.nodes());
        while (!pending.isEmpty()) {
            final var node = pending.removeFirst();
            if (node instanceof AsmConditionalNode conditional) {
                for (final var branch : conditional.branches()) pending.addAll(branch.body());
                continue;
            }
            if (!(node instanceof AsmRawLineNode raw)) return false;
            final var tokens = raw.line().content();
            if (tokens.isEmpty()) continue;
            for (final var token : tokens)
                if (options.definitions().containsKey(token.value())
                        || token.kind() == AsmSourceToken.Kind.DIRECTIVE || token.value().equals("%+"))
                    return false;
            lines.add(new AsmExpansion.Line(tokens.stream().map(AsmExpansion.Token::from).toList(), raw.span(), List.of()));
        }
        try {
            final var program = AsmNasmParser.parse(new AsmExpansion(lines), target).program();
            if (program.sections().size() != 1 || !program.sections().getFirst().section().equals(AsmSection.TEXT)
                    || !program.symbols().symbols().isEmpty()) return false;
            for (final var node : program.sections().getFirst().children()) {
                if (!(node instanceof AsmInstructionNode instruction)) return false;
                for (final var operand : instruction.operands())
                    if (!(operand instanceof AsmRegister || operand instanceof AsmImmediate)) return false;
                final var flow = AsmEffects.analyze(instruction, target).flow();
                if (flow != AsmEffects.Flow.NEXT && flow != AsmEffects.Flow.RETURN) return false;
            }
            return true;
        } catch (final AsmNasmParser.ParseException unsupported) {
            return false;
        }
    }

    private Result independentMoves(final AsmNasmParser.Result parsed, final AsmProgramNode optimized,
                                    final boolean shared) {
        final var program = parsed.program();
        // An inactive branch can redefine even the mnemonic or introduce layout dependencies.
        final boolean variable = (!options.definitions().isEmpty() || source.tokens().stream().anyMatch(token ->
                token.kind() == AsmSourceToken.Kind.DIRECTIVE && (token.value().regionMatches(true, 0, "%if", 0, 3)
                        || token.value().equalsIgnoreCase("%include")))) && !registerAlternatives();
        final var retained = Collections.newSetFromMap(new IdentityHashMap<AsmNode, Boolean>());
        for (final var section : optimized.sections()) retained.addAll(section.children());
        final var sections = new ArrayList<AsmSectionNode>();
        final var safe = new ArrayList<Edit>();
        for (final var section : program.sections()) {
            final var children = new ArrayList<AsmNode>();
            for (final var node : section.children()) {
                if (node instanceof AsmInstructionNode instruction && !retained.contains(node)) {
                    final var line = parsed.origins().get(node);
                    if (!line.trace().isEmpty() || !line.origin().file().equals(source.path()))
                        skip(line, "Protected expansion: " + line.trace().stream().map(AsmExpansion.Frame::kind).toList());
                    else if (variable || !AsmPeepholeVisitor.redundantMove(instruction, target.mode()))
                        skip(line, shared ? "Configuration-dependent rewrite" : "Ambiguous source mapping");
                    else {
                        final var edit = edit(line, "");
                        if (edit != null) {
                            safe.add(edit);
                            continue;
                        }
                    }
                }
                children.add(node);
            }
            sections.add(section.withChildren(children));
        }
        return apply(safe, program.withSections(sections));
    }

    private Result expanded(final AsmProgramNode program) {
        try {
            final var file = AsmSourceFile.parse(source.path(), generate(program, format));
            return new Result(Optional.of(file), List.of(), skipped);
        } catch (final IllegalArgumentException failure) {
            for (final var node : source.nodes())
                skipped.add(new Skip(node.span(), failure.getMessage(), List.of()));
            return unchanged();
        }
    }

    // Only unchanged identities may delimit a run. Reordering and structural changes require regeneration.
    private static boolean map(final AsmProgramNode before, final AsmProgramNode after,
                               final Map<AsmInstructionNode, AsmInstructionNode> changes) {
        if (before.sections().size() != after.sections().size()) return false;
        for (int i = 0; i < before.sections().size(); i++) {
            final var left = before.sections().get(i);
            final var right = after.sections().get(i);
            if (!left.section().equals(right.section())) return false;
            final var old = left.children();
            final var next = right.children();
            final var positions = new IdentityHashMap<AsmNode, Integer>();
            for (int j = 0; j < old.size(); j++) positions.put(old.get(j), j);
            int start = 0;
            int replacement = 0;
            for (int j = 0; j <= next.size(); j++) {
                if (j < next.size() && !positions.containsKey(next.get(j))) continue;
                final int end = j == next.size() ? old.size() : positions.get(next.get(j));
                if (end < start || j != replacement && (end - start != 1 || j - replacement != 1))
                    return false;
                for (int k = start; k < end; k++) {
                    if (!(old.get(k) instanceof AsmInstructionNode instruction)) return false;
                    if (replacement == j) changes.put(instruction, null);
                    else if (next.get(replacement) instanceof AsmInstructionNode updated)
                        changes.put(instruction, updated);
                    else return false;
                }
                start = end + 1;
                replacement = j + 1;
            }
        }
        return true;
    }

    private List<Edit> edits(final AsmNasmParser.Result parsed,
                             final Map<AsmInstructionNode, AsmInstructionNode> changes) {
        final var edits = new ArrayList<Edit>();
        changes.forEach((node, replacement) -> {
            final var line = parsed.origins().get(node);
            final var edit = edit(line, replacement == null ? "" :
                    AsmNasmWriterVisitor.instruction(replacement, target.mode()));
            if (edit != null) edits.add(edit);
        });
        return edits;
    }

    private Edit edit(final AsmExpansion.Line line, final String replacement) {
        final var tokens = line.tokens();
        final int first = tokens.size() > 1 && tokens.get(1).value().equals(":") ? 2 : 0;
        if (!line.trace().isEmpty() || !line.origin().file().equals(source.path())) {
            skip(line, "Protected expansion");
            return null;
        }
        final var span = tokens.get(first).origin().through(tokens.getLast().origin());
        for (final var token : tokens) {
            final var origin = token.origin();
            if (!origin.file().equals(source.path()) || origin.start() < line.origin().start()
                    || origin.end() > line.origin().end()
                    || !source.text().substring(origin.start(), origin.end()).equals(token.value())) {
                skip(line, "Nonliteral source token");
                return null;
            }
        }
        final var original = source.text().substring(span.start(), span.end());
        if (original.contains("\n") || original.contains("\r") || replacement.contains("\n")) {
            skip(line, "Multi-line instruction");
            return null;
        }
        if (replacement.isEmpty()) return new Edit(span, "");
        final var parts = AsmSourceFile.parse(source.path(), replacement).tokens().stream()
                .filter(t -> !t.trivia()).toList();
        if (parts.size() != tokens.size() - first) return new Edit(span, replacement);
        final var text = new StringBuilder(original);
        for (int i = parts.size() - 1; i >= 0; i--) {
            final var old = tokens.get(first + i);
            final var value = parts.get(i).value();
            if (!old.value().equalsIgnoreCase(value))
                text.replace(old.origin().start() - span.start(), old.origin().end() - span.start(), value);
        }
        return new Edit(span, text.toString());
    }

    private Result apply(final List<Edit> edits, final AsmProgramNode expected) {
        if (edits.isEmpty()) return unchanged();
        edits.sort(Comparator.comparingInt(edit -> edit.span().start()));
        final var text = new StringBuilder();
        int offset = 0;
        for (final var edit : edits) {
            text.append(source.text(), offset, edit.span().start()).append(edit.replacement());
            offset = edit.span().end();
        }
        text.append(source.text(), offset, source.text().length());
        try {
            final var file = source.withText(text.toString());
            final var actual = parse(file).program();
            // The implicit text section vanishes when its last instruction is removed.
            final boolean empty = actual.sections().isEmpty() && expected.sections().size() == 1
                    && expected.sections().getFirst().section().equals(AsmSection.TEXT)
                    && expected.sections().getFirst().children().isEmpty()
                    && actual.symbols().symbols().equals(expected.symbols().symbols());
            if (empty || generate(actual, format).equals(generate(expected, format)))
                return new Result(Optional.of(file), edits, skipped);
            return reject(edits, "Reparsed program differs from intended rewrite");
        } catch (final IllegalArgumentException failure) {
            return reject(edits, failure.getMessage());
        }
    }

    private Result reject(final List<Edit> edits, final String message) {
        for (final var edit : edits) skipped.add(new Skip(edit.span(), message, List.of()));
        return unchanged();
    }
}

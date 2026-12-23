package org.dru.agm.asm.verification;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.AsmSymbolReference;

import java.util.*;

import static org.dru.agm.asm.verification.AsmSymbolic.Result.*;

/** Equivalence of one relocatable code section with unchanged, separate data. */
public record AsmModuleCheck(AsmSymbolic.Result result, String observations) {
    private static final AsmFlow.Limits LIMITS = new AsmFlow.Limits(1024, 128);
    private static final List<Long> SEEDS = List.of(17L, 234L);

    public static Optional<String> restriction(final AsmProgramNode p) {
        final var graph = AsmControlFlow.build(p);
        if (graph.layoutSensitive()) return Optional.of("Layout-sensitive code or data");
        final var refs = AsmSymbolAnalysisVisitor.analyze(p);
        if (refs.indirectControl()) return Optional.of("Indirect transfer");
        if (refs.references().stream().anyMatch(r -> r.use() == AsmSymbolAnalysisVisitor.Use.ADDRESS
                || r.use() == AsmSymbolAnalysisVisitor.Use.MEMORY || r.symbol().binding() == AsmBinding.EXTERN))
            return Optional.of("Observable address or external target");
        if (p.sections().stream().filter(AsmModuleCheck::executable).count() != 1)
            return Optional.of("Expected one executable section");
        return Optional.empty();
    }

    private static boolean executable(final AsmSectionNode section) {
        return section.section().flags().contains(AsmSectionFlag.EXECUTE);
    }

    private static Set<AsmSymbol> globals(final AsmProgramNode p) {
        final var symbols = new HashSet<AsmSymbol>();
        for (final var symbol : p.symbols().symbols().values())
            if (symbol.binding() == AsmBinding.GLOBAL) symbols.add(symbol);
        return symbols;
    }

    private static AsmSectionNode text(final AsmProgramNode p) {
        return p.sections().stream().filter(AsmModuleCheck::executable).findFirst().orElseThrow();
    }

    private static List<AsmNode> flatten(final AsmProgramNode p) {
        final var nodes = new ArrayList<AsmNode>();
        text(p).accept(new AsmAbstractVisitor<Void, Void>() {
            @Override
            protected Void visitNode(final AsmNode node, final Void context) {
                switch (node) {
                    case AsmFunctionNode fn -> nodes.add(new AsmLabelNode(fn.symbol()));
                    case AsmLabelNode l -> nodes.add(l);
                    case AsmInstructionNode n -> nodes.add(n);
                    case AsmAlignNode a when a.fill() == null || a.fill() == 0x90 -> { }
                    case AsmSectionNode s -> { }
                    case AsmBlockNode b -> { }
                    default -> throw new IllegalArgumentException("Unsupported executable layout");
                }
                return null;
            }
        }, null);
        return nodes;
    }

    private static AsmFlow flow(final AsmProgramNode p, final List<AsmNode> nodes, final AsmSymbol entry) {
        final var code = new ArrayList<AsmNode>();
        if (entry != null) code.add(new AsmInstructionNode(AsmOpcode.JMP, new AsmSymbolReference(entry)));
        code.addAll(nodes);
        return new AsmFlow(new AsmProgramNode(p.target(), p.symbols(), List.of(new AsmSectionNode(AsmSection.TEXT, code))));
    }

    public static AsmModuleCheck compare(final AsmProgramNode original, final AsmProgramNode candidate,
                                         final Set<AsmSymbol> additional, final Optional<AsmAbi> privateFrames) {
        for (final var p : List.of(original, candidate)) {
            final var reason = restriction(p);
            if (reason.isPresent()) return new AsmModuleCheck(INCONCLUSIVE, reason.get());
        }
        if (!original.target().equals(candidate.target()) || !original.symbols().exports().equals(candidate.symbols().exports())
                || !globals(original).equals(globals(candidate))
                || !original.symbols().constants().equals(candidate.symbols().constants())
                || !original.sections().stream().map(AsmSectionNode::section).toList().equals(
                        candidate.sections().stream().map(AsmSectionNode::section).toList()))
            return new AsmModuleCheck(DIFFERENT, "Target, exports, constants or sections changed");
        for (int i = 0; i < original.sections().size(); i++) {
            final var section = original.sections().get(i);
            if (!executable(section) && section != candidate.sections().get(i))
                return new AsmModuleCheck(INCONCLUSIVE, "Data section changed");
        }
        final var entries = new LinkedHashSet<>(additional);
        final var functions = AsmCallGraph.analyze(AsmControlFlow.build(original)).transfers().keySet();
        final var left = flatten(original);
        final var right = flatten(candidate);
        for (final var node : left)
            if (node instanceof AsmLabelNode l && l.symbol().binding() == AsmBinding.GLOBAL)
                entries.add(l.symbol());
        if (privateFrames.isPresent()) {
            if (java.util.stream.Stream.concat(left.stream(), right.stream()).anyMatch(n ->
                    n instanceof AsmInstructionNode i && (i.opcode() == AsmOpcode.STD || i.opcode() == AsmOpcode.CLD)))
                return new AsmModuleCheck(INCONCLUSIVE, "Direction flag outside ABI model");
            if (text(original).children().stream().anyMatch(n -> !(n instanceof AsmFunctionNode))
                    || text(candidate).children().stream().anyMatch(n -> !(n instanceof AsmFunctionNode))
                    || !functions.containsAll(entries) || entries.isEmpty())
                return new AsmModuleCheck(INCONCLUSIVE, "Expected named function entries");
            return functions(original, candidate, entries, privateFrames.get());
        }
        // Check the physical start and all named functions, including local ones.
        entries.add(null);
        for (final var node : left)
            if (node instanceof AsmLabelNode l && functions.contains(l.symbol())) entries.add(l.symbol());
        int runs = 0;
        for (final var entry : entries) {
            final var a = flow(original, left, entry);
            final var b = flow(candidate, right, entry);
            final var proof = AsmSymbolic.verify(a, b, LIMITS);
            if (proof != EQUIVALENT) return new AsmModuleCheck(proof, "Flow at " + entry);
            for (final long seed : SEEDS) {
                final var input = AsmEmulator.State.random(seed);
                final var x = AsmEmulator.run(a, input, LIMITS);
                final var y = AsmEmulator.run(b, input, LIMITS);
                if (x.inconclusive() || y.inconclusive()) return new AsmModuleCheck(INCONCLUSIVE, "Execution limit");
                if (!x.exit().equals(y.exit()) || !x.state().equals(y.state()))
                    return new AsmModuleCheck(DIFFERENT, "Execution at " + entry + " seed=" + seed);
                runs++;
            }
        }
        return new AsmModuleCheck(EQUIVALENT, runs + " runs matched: registers, flags, memory, faults and exit");
    }

    private static AsmModuleCheck functions(final AsmProgramNode original, final AsmProgramNode candidate,
                                            final Set<AsmSymbol> entries, final AsmAbi abi) {
        final var verifier = new AsmFunctionVerifier(original, abi);
        final var proofs = verifier.verifyRegisters(candidate, entries, LIMITS.steps());
        if (proofs.containsValue(DIFFERENT)) return new AsmModuleCheck(DIFFERENT, "ABI mismatch");
        if (proofs.containsValue(INCONCLUSIVE)) return new AsmModuleCheck(INCONCLUSIVE, "Unsupported function trace");
        final var inputs = SEEDS.stream().map(seed -> abi.enter(AsmEmulator.State.random(seed), 0x10000)).toList();
        final var checks = verifier.differential(candidate, entries, inputs, AsmFunctionVerifier.Contracts.NONE,
                LIMITS.steps(), LIMITS.steps() * abi.word());
        if (checks.values().stream().anyMatch(c -> c != AsmFunctionVerifier.Comparison.MATCH))
            return new AsmModuleCheck(INCONCLUSIVE, checks.toString());
        return new AsmModuleCheck(EQUIVALENT, abi + " private frames, " + entries.size() * inputs.size()
                + " runs matched: result, preserved registers, stack and visible memory");
    }
}

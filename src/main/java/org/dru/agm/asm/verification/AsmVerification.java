package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.operand.AsmSymbolReference;
import org.dru.agm.asm.x86.AsmTarget;
import org.dru.agm.asm.validation.AsmValidationVisitor;

import java.util.*;

/** A proof covers all inputs satisfying the model. A counterexample must replay concretely. */
public record AsmVerification(Verdict verdict, AsmTarget target, AsmFlow.Limits limits, String reason,
                              long verificationNanos, Optional<AsmEmulator.State> counterexample, int x87Depth) {
    public enum Verdict { PROVED, COUNTEREXAMPLE, INCONCLUSIVE }

    public AsmVerification(final Verdict verdict, final AsmTarget target, final AsmFlow.Limits limits,
                           final String reason, final long verificationNanos, final Optional<AsmEmulator.State> counterexample) {
        this(verdict, target, limits, reason, verificationNanos, counterexample, -1);
    }

    public AsmVerification {
        if (x87Depth < -1 || x87Depth > 8) throw new IllegalArgumentException("Invalid x87 depth");
        Objects.requireNonNull(verdict);
        Objects.requireNonNull(target);
        Objects.requireNonNull(limits);
        Objects.requireNonNull(reason);
        if (verificationNanos < 0 || counterexample.isPresent() != (verdict == Verdict.COUNTEREXAMPLE))
            throw new IllegalArgumentException("Invalid verification report");
    }

    public String model() {
        return x87Depth >= 0 ? "Z3 x87 register bit-vectors" : "Z3 integer bit-vectors and flat byte arrays";
    }
    public String assumptions() {
        if (x87Depth >= 0)
            return "Flat x87 register code, contiguous depth " + x87Depth + ", masked exceptions, stack and status observed";
        return "Physical start and global code entries, RET as exit, all GPRs, arithmetic flags, DF, memory and faults observable";
    }
    public int timeoutMillisPerQuery() { return AsmSymbolic.TIMEOUT_MS; }

    public String summary() {
        return verdict + " (" + reason + "), " + model() + ", " + target + ", " + assumptions()
                + ", limits=" + limits + ", ms/query=" + timeoutMillisPerQuery()
                + ", verificationNs=" + verificationNanos;
    }

    static AsmFlow flow(final AsmProgramNode p) {
        if (p.symbols().symbols().values().stream().anyMatch(s -> s.binding() != AsmBinding.LOCAL))
            throw new IllegalArgumentException("Only local symbols are supported");
        AsmValidationVisitor.validate(p);
        return new AsmFlow(p);
    }

    public static AsmVerification check(final AsmProgramNode original, final AsmProgramNode candidate,
                                        final AsmFlow.Limits limits) {
        return check(original, candidate, limits, AsmLinkContracts.NONE);
    }

    /** Use the explicit entry contract only for flat x87 fragments with a matching exit. */
    public static AsmVerification check(final AsmProgramNode original, final AsmProgramNode candidate,
                                        final AsmFlow.Limits limits, final int depth) {
        final var report = check(original, candidate, limits);
        if (depth < 0 || report.verdict() != Verdict.INCONCLUSIVE) return report;
        final long start = System.nanoTime();
        final var fragments = new ArrayList<AsmProgramNode>();
        final var exits = new HashSet<Boolean>();
        for (final var program : List.of(original, candidate)) {
            if (program.sections().size() != 1 || !program.symbols().symbols().isEmpty()) return report;
            final var section = program.sections().getFirst();
            final var nodes = section.children();
            if (!section.section().equals(AsmSection.TEXT) || nodes.size() > limits.steps()) return report;
            final boolean ret = !nodes.isEmpty() && nodes.getLast() instanceof AsmInstructionNode last
                    && last.opcode() == AsmOpcode.RET && last.operands().isEmpty();
            exits.add(ret);
            final var body = nodes.subList(0, nodes.size() - (ret ? 1 : 0));
            if (body.stream().anyMatch(n -> !(n instanceof AsmInstructionNode))) return report;
            fragments.add(program.withSections(List.of(section.withChildren(body))));
        }
        if (exits.size() != 1 || AsmX87Symbolic.verify(fragments.getFirst(), fragments.getLast(), depth,
                AsmX87Symbolic.Observation.STATUS) != AsmSymbolic.Result.EQUIVALENT) return report;
        return new AsmVerification(Verdict.PROVED, original.target(), limits, "UNSAT for x87 stack and status",
                report.verificationNanos() + System.nanoTime() - start, Optional.empty(), depth);
    }

    private static Set<AsmSymbol> globals(final AsmProgramNode program) {
        final var result = new LinkedHashSet<AsmSymbol>();
        for (final var symbol : program.symbols().symbols().values())
            if (symbol.binding() == AsmBinding.GLOBAL) result.add(symbol);
        return result;
    }

    public static List<AsmSymbol> globalEntries(final AsmProgramNode program) {
        final var entries = new ArrayList<AsmSymbol>();
        final var visitor = new AsmAbstractVisitor<Void, Void>() {
            @Override
            protected Void visitNode(final AsmNode node, final Void context) {
                final var symbol = switch (node) {
                    case AsmLabelNode l when l.position() == null -> l.symbol();
                    case AsmFunctionNode f -> f.symbol();
                    default -> null;
                };
                if (symbol != null && symbol.binding() == AsmBinding.GLOBAL) entries.add(symbol);
                return null;
            }
        };
        for (final var section : program.sections())
            if (section.section().flags().contains(AsmSectionFlag.EXECUTE)) section.accept(visitor, null);
        return List.copyOf(entries);
    }

    private static AsmFlow entry(final AsmProgramNode program, final List<AsmNode> code, final AsmSymbol symbol) {
        final var nodes = new ArrayList<AsmNode>();
        if (symbol != null) nodes.add(new AsmInstructionNode(AsmOpcode.JMP, new AsmSymbolReference(symbol)));
        nodes.addAll(code);
        return new AsmFlow(new AsmProgramNode(program.target(), program.symbols(),
                List.of(new AsmSectionNode(AsmSection.TEXT, nodes))));
    }

    public static AsmVerification check(final AsmProgramNode original, final AsmProgramNode candidate,
                                        final AsmFlow.Limits limits, final AsmLinkContracts contracts) {
        if (!original.target().equals(candidate.target()))
            throw new IllegalArgumentException("Targets differ");
        final long start = System.nanoTime();
        final var target = original.target();
        final var globals = globals(original);
        final var named = globals.isEmpty() ? List.<AsmSymbol>of() : globalEntries(original);
        final var scope = " entries=" + named.stream().map(AsmSymbol::name).toList()
                + ", addresses=" + contracts.addresses() + ", symbolic=" + contracts.symbolicBases()
                + ", atomic calls=" + contracts.calls().keySet();
        try {
            if (contracts.equals(AsmLinkContracts.NONE) && List.of(original, candidate).stream()
                    .allMatch(p -> p.symbols().symbols().values().stream().allMatch(s -> s.binding() == AsmBinding.LOCAL)))
                return compare(flow(original), flow(candidate), limits, target, start, "");
            AsmValidationVisitor.validate(original);
            AsmValidationVisitor.validate(candidate);
            if (!globals.equals(globals(candidate)) || !original.symbols().exports().equals(candidate.symbols().exports())
                    || !original.origin().equals(candidate.origin()) || !original.symbols().constants().equals(candidate.symbols().constants())
                    || !original.sections().stream().map(AsmSectionNode::section).toList().equals(
                            candidate.sections().stream().map(AsmSectionNode::section).toList()))
                throw new IllegalArgumentException("Public interface or sections changed");
            final var left = contracts.lower(original);
            final var right = contracts.lower(candidate);
            for (int i = 0; i < original.sections().size(); i++) {
                final var section = original.sections().get(i);
                if (section.section().flags().contains(AsmSectionFlag.EXECUTE)) continue;
                if (section != candidate.sections().get(i) || section.children().stream().anyMatch(n ->
                        !(n instanceof AsmLabelNode || n instanceof AsmAlignNode
                                || n instanceof AsmReserveNode reserve && reserve.difference() == null
                                || n instanceof AsmDataNode data && data.references().isEmpty())))
                    throw new IllegalArgumentException("Expected unchanged data without embedded relocations");
            }
            final var entries = new ArrayList<AsmSymbol>();
            entries.add(null);
            entries.addAll(named);
            AsmVerification unknown = null;
            for (final var symbol : entries) {
                final var report = compare(entry(original, left, symbol), entry(candidate, right, symbol),
                        limits, target, start, " entry=" + (symbol == null ? "#start" : symbol.name()) + scope);
                if (report.verdict() == Verdict.COUNTEREXAMPLE) return report;
                if (report.verdict() == Verdict.INCONCLUSIVE && unknown == null) unknown = report;
            }
            if (unknown != null) return unknown;
            return new AsmVerification(Verdict.PROVED, target, limits, "UNSAT at #start and named" + scope,
                    System.nanoTime() - start, Optional.empty());
        } catch (final IllegalArgumentException unsupported) {
            return new AsmVerification(Verdict.INCONCLUSIVE, target, limits, unsupported.getMessage() + scope,
                    System.nanoTime() - start, Optional.empty());
        }
    }

    private static AsmVerification compare(final AsmFlow a, final AsmFlow b, final AsmFlow.Limits limits,
                                           final AsmTarget target, final long start, final String scope) {
        final var decision = AsmSymbolic.check(a, b, limits);
        var reason = decision.reason();
        final var verdict = switch (decision.result()) {
            case EQUIVALENT -> Verdict.PROVED;
            case INCONCLUSIVE -> Verdict.INCONCLUSIVE;
            case DIFFERENT -> {
                final var x = AsmEmulator.run(a, decision.input(), limits);
                final var y = AsmEmulator.run(b, decision.input(), limits);
                if (!x.inconclusive() && !y.inconclusive()
                        && (!x.exit().equals(y.exit()) || !x.state().equals(y.state())))
                    yield Verdict.COUNTEREXAMPLE;
                reason = "SAT model did not reproduce in the emulator";
                yield Verdict.INCONCLUSIVE;
            }
        };
        return new AsmVerification(verdict, target, limits, reason + scope,
                System.nanoTime() - start, verdict == Verdict.COUNTEREXAMPLE
                ? Optional.of(decision.input()) : Optional.empty());
    }
}

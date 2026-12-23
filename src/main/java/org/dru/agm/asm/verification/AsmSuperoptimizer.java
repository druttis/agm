package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.optimization.AsmOptimizationSearch.Cost;

import java.util.*;
import java.util.function.Predicate;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Enumerate shorter straight-line programs, then prove concrete rewrite rules. */
public final class AsmSuperoptimizer {
    private AsmSuperoptimizer() {}

    public static final class Rule {
        private final AsmSequence before;
        private final AsmSequence after;

        private Rule(final AsmSequence before, final AsmSequence after) {
            this.before = before;
            this.after = after;
        }

        public AsmSequence before() { return before; }
        public AsmSequence after() { return after; }

        public AsmSequence apply(final AsmSequence input) {
            if (!input.target().equals(before.target()))
                throw new IllegalArgumentException("Targets differ");
            final var out = new ArrayList<AsmInstructionNode>();
            for (int i = 0; i < input.code().size();) {
                int j = 0;
                while (j < before.code().size() && i + j < input.code().size()) {
                    final var expected = before.code().get(j);
                    final var actual = input.code().get(i + j);
                    if (expected.opcode() != actual.opcode() || !expected.operands().equals(actual.operands()))
                        break;
                    j++;
                }
                if (j == before.code().size()) {
                    out.addAll(after.code());
                    i += j;
                } else {
                    out.add(input.code().get(i++));
                }
            }
            return out.size() == input.code().size() ? input : new AsmSequence(input.target(), out);
        }
    }

    private static List<AsmInstructionNode> alphabet(final AsmSequence input) {
        final var regs = new LinkedHashSet<AsmRegister>();
        final var args = new LinkedHashSet<AsmOperand>();
        for (final var n : input.code())
            for (final var a : n.operands()) {
                args.add(a);
                if (a instanceof AsmRegister r)
                    regs.add(r);
            }
        for (final long k : new long[]{0, 1, -1})
            args.add(new AsmImmediate(k));
        final var alphabet = new ArrayList<AsmInstructionNode>();
        for (final var r : regs) {
            for (final var op : List.of(NOT, NEG, INC, DEC))
                alphabet.add(new AsmInstructionNode(op, r));
            for (final var arg : args) {
                if (arg instanceof AsmRegister src && src.size() != r.size())
                    continue;
                for (final var op : List.of(MOV, ADD, SUB, AND, OR, XOR, TEST, CMP)) {
                    final var n = new AsmInstructionNode(op, r, arg);
                    try {
                        AsmInstructions.resolve(n, input.target());
                        alphabet.add(n);
                    } catch (final IllegalArgumentException unsupported) {
                        // Different immediate widths and incompatible register encodings.
                    }
                }
            }
        }
        return alphabet;
    }

    public static Optional<Rule> discover(final AsmSequence input, final int budget) {
        final var rules = new ArrayList<Rule>();
        enumerate(input, budget, candidate -> {
            if (!AsmSymbolic.equivalent(input, candidate))
                return false;
            rules.add(new Rule(input, candidate));
            return true;
        });
        return rules.stream().findFirst();
    }

    public record Candidate(AsmSequence sequence, Cost cost, AsmVerification verification) {}

    public record Comparison(AsmSequence input, Cost original, AsmProcessor cpu, AsmNasmFormat format,
                             int budget, int enumerated, AsmFlow.Limits limits, List<Candidate> candidates,
                             Map<AsmOptimizationGoal, AsmSequence> selected) {
        public Comparison {
            candidates = List.copyOf(candidates);
            selected = Map.copyOf(selected);
        }

        public String summary() {
            final var text = new StringJoiner(System.lineSeparator());
            text.add(cpu + " " + format + " " + input.target() + " enumerated=" + enumerated
                    + "/" + budget + " limits=" + limits);
            text.add("original bytes=" + original.bytes() + " cycles=" + original.cycles());
            for (int i = 0; i < candidates.size(); i++) {
                final var row = candidates.get(i);
                text.add("candidate " + i + " bytes=" + row.cost.bytes() + " cycles=" + row.cost.cycles()
                        + " " + row.verification.summary());
            }
            final var sequences = candidates.stream().map(Candidate::sequence).toList();
            for (final var goal : AsmOptimizationGoal.OBJECT_GOALS) {
                final var index = sequences.indexOf(selected.get(goal));
                text.add(goal + " " + (index < 0 ? "original" : "candidate " + index));
            }
            return text.toString();
        }
    }

    /** Measure each survivor once, then use the same proofs and costs for all goals. */
    public static Comparison compare(final AsmSequence input, final int budget, final AsmProcessor cpu,
                                     final AsmNasmFormat format, final AsmFlow.Limits limits) {
        Objects.requireNonNull(limits);
        final var candidates = new ArrayList<Candidate>();
        final var original = input.program();
        final int count = enumerate(input, budget, candidate -> {
            final var program = candidate.program();
            final var proof = AsmVerification.check(original, program, limits);
            candidates.add(new Candidate(candidate, Cost.measure(program, cpu, format), proof));
            return false;
        });
        final var baseline = Cost.measure(original, cpu, format);
        final var selected = new EnumMap<AsmOptimizationGoal, AsmSequence>(AsmOptimizationGoal.class);
        for (final var goal : AsmOptimizationGoal.OBJECT_GOALS) {
            var best = baseline;
            selected.put(goal, input);
            for (final var candidate : candidates) {
                if (candidate.verification.verdict() == AsmVerification.Verdict.PROVED
                        && candidate.cost.betterThan(best, goal)) {
                    selected.put(goal, candidate.sequence);
                    best = candidate.cost;
                }
            }
        }
        return new Comparison(input, baseline, cpu, format, budget, count, limits, candidates, selected);
    }

    private static int enumerate(final AsmSequence input, final int budget, final Predicate<AsmSequence> stop) {
        for (final var node : input.code())
            if (node.opcode() == PUSH || node.opcode() == POP || node.opcode() == LEA
                    || node.operands().stream().anyMatch(AsmMemory.class::isInstance))
                throw new IllegalArgumentException("Synthesis requires register-only instructions");
        if (budget <= 0 || input.code().size() > 6)
            throw new IllegalArgumentException("Expected a positive budget and at most six instructions");
        if (input.code().isEmpty())
            return 0;
        final var alphabet = alphabet(input);
        final var samples = new ArrayList<AsmEmulator.State>();
        for (int i = 0; i < 12; i++)
            samples.add(AsmEmulator.State.random(0x5eedL + i));
        final var expected = samples.stream().map(s -> AsmEmulator.run(input, s)).toList();
        final int size = alphabet.size();
        final int count = 1 + (input.code().size() > 1 ? size : 0)
                + (input.code().size() > 2 ? size * size : 0);
        candidates:
        for (int i = 0; i < Math.min(count, budget); i++) {
            final int pair = i - 1 - size;
            final List<AsmInstructionNode> code = i == 0 ? List.of() : pair < 0
                    ? List.of(alphabet.get(i - 1))
                    : List.of(alphabet.get(pair / size), alphabet.get(pair % size));
            final var candidate = new AsmSequence(input.target(), code);
            for (int j = 0; j < samples.size(); j++)
                if (!expected.get(j).equals(AsmEmulator.run(candidate, samples.get(j))))
                    continue candidates;
            if (stop.test(candidate))
                return i + 1;
        }
        return Math.min(count, budget);
    }
}

package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.module.AsmBinding;
import org.dru.agm.asm.x86.AsmTarget;
import org.dru.agm.asm.validation.AsmValidationVisitor;

import java.util.*;

/** A proof covers all inputs satisfying the model. A counterexample must replay concretely. */
public record AsmVerification(Verdict verdict, AsmTarget target, AsmFlow.Limits limits, String reason,
                              long verificationNanos, Optional<AsmEmulator.State> counterexample) {
    public enum Verdict { PROVED, COUNTEREXAMPLE, INCONCLUSIVE }

    public AsmVerification {
        Objects.requireNonNull(verdict);
        Objects.requireNonNull(target);
        Objects.requireNonNull(limits);
        Objects.requireNonNull(reason);
        if (verificationNanos < 0 || counterexample.isPresent() != (verdict == Verdict.COUNTEREXAMPLE))
            throw new IllegalArgumentException("Invalid verification report");
    }

    public String model() { return "Z3 integer bit-vectors and flat byte arrays"; }
    public String assumptions() {
        return "Single entry, local labels, RET as exit, all GPRs, arithmetic flags, DF, memory and faults observable";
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
        if (!original.target().equals(candidate.target()))
            throw new IllegalArgumentException("Targets differ");
        final long start = System.nanoTime();
        final AsmFlow a;
        final AsmFlow b;
        try {
            a = flow(original);
            b = flow(candidate);
        } catch (final IllegalArgumentException unsupported) {
            return new AsmVerification(Verdict.INCONCLUSIVE, original.target(), limits, unsupported.getMessage(),
                    System.nanoTime() - start, Optional.empty());
        }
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
        return new AsmVerification(verdict, original.target(), limits, reason,
                System.nanoTime() - start, verdict == Verdict.COUNTEREXAMPLE
                ? Optional.of(decision.input()) : Optional.empty());
    }
}

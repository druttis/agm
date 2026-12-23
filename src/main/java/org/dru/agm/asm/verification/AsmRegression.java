package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.module.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.function.UnaryOperator;

/** Reproducible, concrete comparison. Keep the actual input even when a generator seed is known. */
public record AsmRegression(String pass, long seed, AsmFlow.Limits limits, AsmEmulator.State input,
                            AsmProgramNode original, AsmProgramNode candidate, Optional<AsmObservations> observations) {
    public AsmRegression(final String pass, final long seed, final AsmFlow.Limits limits, final AsmEmulator.State input,
                         final AsmProgramNode original, final AsmProgramNode candidate) {
        this(pass, seed, limits, input, original, candidate, Optional.empty());
    }

    public AsmRegression {
        Objects.requireNonNull(limits);
        if (pass.isBlank() || input.fault() != null || !original.target().equals(candidate.target()))
            throw new IllegalArgumentException("Invalid regression case");
        observations.ifPresent(o -> {
            if (o.registers().stream().anyMatch(r -> !r.availableIn(original.target())))
                throw new IllegalArgumentException("Unavailable observed register");
        });
        AsmVerification.flow(original);
        AsmVerification.flow(candidate);
    }

    public record Difference(String field, Object before, Object after) {}
    public record Replay(AsmEmulator.Execution original, AsmEmulator.Execution candidate,
                         Optional<AsmObservations> observations) {
        public Replay(final AsmEmulator.Execution original, final AsmEmulator.Execution candidate) {
            this(original, candidate, Optional.empty());
        }

        public boolean complete() { return !original.inconclusive() && !candidate.inconclusive(); }

        public Optional<Difference> difference() {
            if (!complete())
                throw new IllegalStateException("Incomplete replay");
            if (observations.isPresent()) return observations.get().difference(this);
            final var a = original.state();
            final var b = candidate.state();
            if (!Objects.equals(a.fault(), b.fault()))
                return Optional.of(new Difference("fault", a.fault(), b.fault()));
            if (!original.exit().equals(candidate.exit()))
                return Optional.of(new Difference("exit", original.exit(), candidate.exit()));
            for (int i = 0; i < a.registers().size(); i++)
                if (!a.registers().get(i).equals(b.registers().get(i)))
                    return Optional.of(new Difference("r" + i, a.registers().get(i), b.registers().get(i)));
            for (final var flag : Flag.values())
                if (!Objects.equals(a.flags().get(flag), b.flags().get(flag)))
                    return Optional.of(new Difference(flag.name(), a.flags().get(flag), b.flags().get(flag)));
            final var addresses = new TreeSet<>(a.memory().cells().keySet());
            addresses.addAll(b.memory().cells().keySet());
            for (final long address : addresses)
                if (!a.memory().at(address).equals(b.memory().at(address)))
                    return Optional.of(new Difference("byte[" + address + "]", a.memory().at(address), b.memory().at(address)));
            return Optional.empty();
        }
    }

    public Replay replay() {
        return new Replay(AsmEmulator.run(AsmVerification.flow(original), input, limits),
                AsmEmulator.run(AsmVerification.flow(candidate), input, limits), observations);
    }

    public AsmRegression minimize() {
        return minimize(null);
    }

    /** With a pass, regenerate the candidate after every deletion from the input. */
    public AsmRegression minimize(final UnaryOperator<AsmProgramNode> optimizer) {
        final var expected = replay().difference().orElseThrow(() -> new IllegalStateException("No discrepancy"));
        var current = this;
        if (optimizer != null) {
            current = new AsmRegression(pass, seed, limits, input, original, optimizer.apply(original), observations);
            if (!current.replay().difference().equals(Optional.of(expected)))
                throw new IllegalArgumentException("Pass does not reproduce the discrepancy");
        }
        boolean changed;
        do {
            changed = false;
            for (final boolean before : optimizer == null ? List.of(true, false) : List.of(true)) {
                final var p = before ? current.original : current.candidate;
                final var nodes = p.sections().getFirst().children();
                for (int i = nodes.size() - 1; i >= 0; i--) {
                    final var reduced = remove(p, i);
                    if (reduced == null)
                        continue;
                    final var left = before ? reduced : current.original;
                    final var right = optimizer != null ? optimizer.apply(left) : before ? current.candidate : reduced;
                    final var trial = new AsmRegression(pass, seed, limits, input, left, right, observations);
                    final var result = trial.replay();
                    if (result.complete() && result.difference().equals(Optional.of(expected))) {
                        current = trial;
                        changed = true;
                        break;
                    }
                }
            }
        } while (changed);
        return current;
    }

    private static AsmProgramNode remove(final AsmProgramNode p, final int index) {
        final var section = p.sections().getFirst();
        final var nodes = new ArrayList<>(section.children());
        var table = p.symbols();
        if (nodes.remove(index) instanceof AsmLabelNode label) {
            final var symbols = new ArrayList<>(table.symbols().values());
            symbols.remove(label.symbol());
            table = new AsmSymbolTable(symbols, List.of());
        }
        final var reduced = new AsmProgramNode(p.target(), table, List.of(section.withChildren(nodes)));
        try {
            AsmVerification.flow(reduced);
            return reduced;
        } catch (final IllegalArgumentException danglingJump) {
            return null;
        }
    }

    public void save(final Path file) throws IOException {
        AsmRegressionFile.save(this, file);
    }

    public static AsmRegression load(final Path file) throws IOException {
        return AsmRegressionFile.load(file);
    }
}

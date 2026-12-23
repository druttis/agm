package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.optimization.AsmOptimizationGoal.*;
import static org.dru.agm.asm.optimization.AsmProcessor.SKYLAKE;
import static org.dru.agm.asm.verification.AsmVerification.Verdict.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmVerifiedSearchTest {
    private static final AsmFlow.Limits LIMITS = new AsmFlow.Limits(64, 16);

    private static AsmInstructionNode op(final AsmOpcode op, final AsmOperand... args) {
        return new AsmInstructionNode(op, args);
    }

    private static AsmRegression refute(final AsmProgramNode original, final AsmProgramNode candidate) {
        final var report = AsmVerification.check(original, candidate, LIMITS);
        assertEquals(COUNTEREXAMPLE, report.verdict(), report::summary);
        final var test = new AsmRegression("negative-control", -15, LIMITS,
                report.counterexample().orElseThrow(), original, candidate);
        assertTrue(test.replay().difference().isPresent());
        return test;
    }

    @Test
    void distinguishProofLimitsUnsupportedCodeAndWitness() {
        final var p = program(op(NOT, RAX), op(NOT, RAX));
        final var proof = AsmVerification.check(p, program(), LIMITS);
        assertEquals(PROVED, proof.verdict());
        assertTrue(proof.counterexample().isEmpty());
        assertEquals(LIMITS, proof.limits());
        assertTrue(proof.summary().contains(proof.model()));
        assertTrue(proof.summary().contains(proof.assumptions()));
        assertTrue(proof.verificationNanos() > 0);
        final var limited = AsmVerification.check(p, program(), new AsmFlow.Limits(1, 1));
        assertEquals(INCONCLUSIVE, limited.verdict());
        assertTrue(limited.counterexample().isEmpty());
        assertTrue(limited.reason().contains("Step limit"));
        final var label = new AsmSymbol("join", AsmBinding.LOCAL);
        final var branch = program(op(JZ, new AsmSymbolReference(label)), op(NOP), new AsmLabelNode(label));
        final var paths = AsmVerification.check(branch, p, new AsmFlow.Limits(4, 1));
        assertEquals(INCONCLUSIVE, paths.verdict());
        assertTrue(paths.reason().contains("Path limit"));
        assertEquals(INCONCLUSIVE, AsmVerification.check(program(op(FSIN)), program(), LIMITS).verdict());
        final var global = new AsmSymbol("start", AsmBinding.GLOBAL);
        assertEquals(INCONCLUSIVE, AsmVerification.check(program(new AsmLabelNode(global)), program(), LIMITS).verdict());
        final var cf = refute(program(op(ADD, EAX, new AsmImmediate(1))), program(op(INC, EAX)));
        assertEquals("CF", cf.replay().difference().orElseThrow().field());
    }

    @Test
    void replayPermissionFaultAndInitialMemory() {
        final var mem = new AsmMemory(AsmOperandSize.BYTE, RAX, RCX, 2, -1);
        final var load = op(MOV, AL, mem);
        final var a = program(load, op(MOV, AL, new AsmImmediate(0)));
        final var b = program(op(MOV, AL, new AsmImmediate(0)));
        final var denied = refute(a, b).replay().difference().orElseThrow();
        assertEquals("fault", denied.field());
        assertFalse(((AsmMemoryImage.Fault) denied.before()).write());
        final var loaded = refute(program(load), a).replay();
        assertNull(loaded.original().state().fault());
        assertNotEquals(0, loaded.original().state().registers().getFirst() & 255);
        final var store = refute(program(op(MOV, mem, new AsmImmediate(7))),
                program(op(MOV, mem, new AsmImmediate(8))));
        assertTrue(store.replay().difference().orElseThrow().field().startsWith("byte["));
    }

    @Test
    void replayStackPermissionsInEveryMode(@TempDir final Path temp) throws Exception {
        for (final var mode : AsmMode.values()) {
            final var target = new AsmTarget(mode, Set.of());
            final var r = switch (mode) {
                case BITS16 -> AX;
                case BITS32 -> EAX;
                case BITS64 -> RAX;
            };
            final var before = new AsmSequence(target, List.of(op(PUSH, r), op(POP, r))).program();
            final var after = new AsmSequence(target, List.of()).program();
            final var regression = refute(before, after);
            final var file = temp.resolve(mode + ".properties");
            regression.save(file);
            final var loaded = AsmRegression.load(file);
            assertEquals(target, loaded.original().target());
            assertEquals(regression.replay(), loaded.replay());
        }
    }

    @Test
    void shrinkWithAndWithoutRerunningThePass() {
        final var test = refute(program(op(NOP), op(MOV, EAX, EAX), op(NOP)), program(op(NOP)));
        for (final var reduced : List.of(test.minimize(), test.minimize(p -> program()))) {
            assertEquals(1, reduced.original().sections().getFirst().children().size());
            assertTrue(reduced.candidate().sections().getFirst().children().isEmpty());
            assertEquals(test.replay().difference(), reduced.replay().difference());
            assertSame(reduced, reduced.minimize());
        }
        assertThrows(IllegalArgumentException.class, () -> test.minimize(AsmOptimizer::optimize));
    }

    @Test
    void persistedCounterexampleKeepsBranchTargetAndMemory(@TempDir final Path temp) throws Exception {
        final var label = new AsmSymbol("done", AsmBinding.LOCAL);
        final var mem = new AsmMemory(AsmOperandSize.BYTE, RAX, RCX, 2, -1);
        final var p = program(op(JZ, new AsmSymbolReference(label)), op(MOV, AL, mem), new AsmLabelNode(label));
        final var test = refute(p, program());
        final var path = temp.resolve("replay.properties");
        test.save(path);
        assertThrows(FileAlreadyExistsException.class, () -> test.save(path));
        final var loaded = AsmRegression.load(path);
        assertEquals(test.input(), loaded.input());
        assertEquals(test.limits(), loaded.limits());
        assertEquals(test.original().target(), loaded.original().target());
        assertEquals(test.seed(), loaded.seed());
        assertEquals(test.pass(), loaded.pass());
        assertEquals(test.replay(), loaded.replay());
        final var seeded = new AsmRegression("random", 71, LIMITS, AsmEmulator.State.random(71), p, program());
        final var seededPath = temp.resolve("seeded.properties");
        seeded.save(seededPath);
        assertEquals(seeded.input(), AsmRegression.load(seededPath).input());
        Files.writeString(path, "version=2");
        assertThrows(IOException.class, () -> AsmRegression.load(path));
    }

    @Test
    void replayStoredRegressionAgainstCurrentPeephole() throws Exception {
        final var resource = getClass().getResource("/verification/eax-self-move.properties");
        final var test = AsmRegression.load(Path.of(Objects.requireNonNull(resource).toURI()));
        assertEquals(new AsmRegression.Difference("r0", 0L, 1L << 32), test.replay().difference().orElseThrow());
        final var current = AsmPeepholeVisitor.optimize(test.original());
        assertEquals(PROVED, AsmVerification.check(test.original(), current, test.limits()).verdict());
    }

    @Test
    @Tag("native")
    void searchRequiresProofEvenWhenCandidateIsCheaper() {
        final var p = program(op(MOV, RAX, RAX), op(RET));
        final var accepted = AsmOptimizationSearch.searchVerified(p, SIZE, SKYLAKE, AsmNasmFormat.BIN, 4, LIMITS);
        assertTrue(accepted.summary().contains("PROVED"));
        assertTrue(accepted.search().selected().bytes() < accepted.search().original().bytes());
        assertTrue(accepted.trials().stream().anyMatch(AsmOptimizationSearch.Trial::accepted));
        assertTrue(accepted.trials().stream().filter(AsmOptimizationSearch.Trial::accepted)
                .allMatch(t -> t.verification().verdict() == PROVED));
        for (final var input : List.of(p, program(op(MOV, RAX, RAX), op(FSIN), op(RET)))) {
            final var limits = input == p ? new AsmFlow.Limits(1, 1) : LIMITS;
            final var rejected = AsmOptimizationSearch.searchVerified(input, SIZE, SKYLAKE, AsmNasmFormat.BIN, 4, limits);
            assertSame(input, rejected.search().program());
            assertFalse(rejected.trials().isEmpty());
            assertTrue(rejected.trials().stream().allMatch(t -> !t.accepted()
                    && t.verification().verdict() == INCONCLUSIVE));
        }
    }

    @Test
    @Tag("native")
    void reportMeasuredSuperoptimizerExample(final TestReporter reporter) {
        final var input = AsmSequence.from(program(op(MOV, EAX, new AsmImmediate(0)), op(NOT, EAX)));
        final var comparison = AsmSuperoptimizer.compare(input, 256, SKYLAKE, AsmNasmFormat.BIN, LIMITS);
        assertEquals(7, comparison.original().bytes());
        assertEquals(Set.of(AsmOptimizationGoal.SIZE, AsmOptimizationGoal.SPEED, AsmOptimizationGoal.BALANCED),
                comparison.selected().keySet());
        for (final var goal : AsmOptimizationGoal.OBJECT_GOALS) {
            final var selected = comparison.selected().get(goal);
            assertEquals(1, selected.code().size());
            assertEquals(List.of(EAX, new AsmImmediate(-1)), selected.code().getFirst().operands());
            assertTrue(comparison.summary().contains(goal + " candidate"));
        }
        reporter.publishEntry("comparison", comparison.summary());
    }

    @Test
    @Tag("native")
    void superoptimizerRanksTheSameCandidatesByAllGoals() {
        final var input = AsmSequence.from(program(op(NOT, RAX), op(NOT, RAX), op(NOP)));
        final var report = AsmSuperoptimizer.compare(input, 16, SKYLAKE, AsmNasmFormat.BIN, LIMITS);
        assertEquals(16, report.enumerated());
        assertTrue(report.candidates().size() >= 2);
        for (final var goal : AsmOptimizationGoal.OBJECT_GOALS)
            assertTrue(report.selected().get(goal).code().isEmpty());
        for (final var row : report.candidates()) {
            assertEquals(PROVED, row.verification().verdict());
            assertTrue(row.verification().verificationNanos() > 0);
            assertEquals(AsmScheduler.estimate(row.sequence().program(), SKYLAKE), row.cost().cycles());
            assertEquals(row.sequence().code().isEmpty() ? 0 : 3, row.cost().bytes());
        }
        final var blocked = AsmSuperoptimizer.compare(input, 1, SKYLAKE, AsmNasmFormat.BIN, new AsmFlow.Limits(1, 1));
        assertEquals(INCONCLUSIVE, blocked.candidates().getFirst().verification().verdict());
        assertTrue(blocked.selected().values().stream().allMatch(p -> p == input));
    }
}

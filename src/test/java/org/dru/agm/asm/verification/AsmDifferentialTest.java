package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.time.Duration;
import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmDifferentialTest {
    private static final AsmFlow.Limits LIMITS = new AsmFlow.Limits(64, 8);
    private static final AsmTarget LONG = new AsmTarget(AsmMode.BITS64, Set.of());
    @TempDir Path temp;

    private static AsmInstructionNode op(final AsmOpcode op, final AsmOperand... args) {
        return new AsmInstructionNode(op, args);
    }

    private static AsmProgramNode program(final AsmInstructionNode... code) {
        return new AsmProgramNode(LONG, new AsmSymbolTable(List.of(), List.of()),
                List.of(new AsmSectionNode(AsmSection.TEXT, List.of(code))));
    }

    private static AsmRegression test(final AsmProgramNode a, final AsmProgramNode b, final AsmObservations contract) {
        return new AsmRegression("negative-control", 123, LIMITS, AsmEmulator.State.random(123), a, b,
                Optional.of(contract));
    }

    @Test
    void selectedViewsAndPersistedFirstDifference() throws Exception {
        final var a = program(op(MOV, AX, new AsmImmediate(0x1234)), op(CLD));
        final var b = program(op(MOV, AX, new AsmImmediate(0x1334)), op(STD));
        final var low = new AsmObservations(Set.of(AL), Set.of(), List.of(), true, true);
        assertTrue(test(a, b, low).replay().difference().isEmpty());
        final var flags = new AsmObservations(Set.of(AL), Set.of(Flag.DF), List.of(), true, true);
        assertEquals("DF", test(a, b, flags).replay().difference().orElseThrow().field());
        final var both = new AsmObservations(Set.of(AH), Set.of(Flag.DF), List.of(), true, true);
        final var regression = test(a, b, both);
        final var expected = new AsmRegression.Difference("AH", 18L, 19L);
        assertEquals(expected, regression.replay().difference().orElseThrow());
        final var file = temp.resolve("case.properties");
        regression.minimize().save(file);
        final var loaded = AsmRegression.load(file);
        assertEquals(Optional.of(both), loaded.observations());
        assertEquals(expected, loaded.replay().difference().orElseThrow());
        assertThrows(FileAlreadyExistsException.class, () -> loaded.save(file));
        assertThrows(IllegalArgumentException.class, () -> new AsmObservations.Range(-1, 2));
    }

    @Test
    void memoryFaultsAndExits() throws Exception {
        final var memory = new AsmMemory(AsmOperandSize.DWORD, RDI, 0);
        final var a = program(op(MOV, memory, new AsmImmediate(0x1234)));
        final var b = program(op(MOV, memory, new AsmImmediate(0x5678)));
        final var input = AsmEmulator.State.random(123);
        final long base = input.registers().get(RDI.index());
        final var range = new AsmObservations.Range(base + 1, 3);
        final var contract = new AsmObservations(Set.of(), Set.of(), List.of(range), true, true);
        final var file = temp.resolve("memory.properties");
        test(a, b, contract).save(file);
        assertEquals("byte[" + Long.toUnsignedString(base + 1) + "]",
                AsmRegression.load(file).replay().difference().orElseThrow().field());
        final var denied = new AsmEmulator.State(input.registers(), input.flags(), AsmMemoryImage.UNMAPPED, null);
        final var read = program(op(MOV, EAX, memory));
        final var fault = new AsmRegression("access", 123, LIMITS, denied, a, read, Optional.of(contract));
        assertEquals("fault", fault.replay().difference().orElseThrow().field());
        final var exitOnly = new AsmObservations(Set.of(), Set.of(), List.of(), true, false);
        assertEquals("exit", test(program(op(RET)), program(op(NOP)), exitOnly)
                .replay().difference().orElseThrow().field());
        assertTrue(test(a, b, exitOnly).replay().difference().isEmpty());
    }

    @Test
    @Tag("native")
    void compareOptimizationRules() throws Exception {
        final var runner = new ProgramRunner(temp, Duration.ofSeconds(15));
        final var overwrite = op(CMP, RDX, RCX);
        final var cases = Map.of(
                "self-move", program(op(MOV, RAX, RAX), op(INC, RDX)),
                "repeated-cmp", program(overwrite, op(MOV, R8, R9), overwrite),
                "repeated-test", program(op(TEST, AX, BX), op(MOV, R8, R9), op(TEST, AX, BX)),
                "repeated-lea", program(op(LEA, RAX, new AsmMemory(AsmOperandSize.QWORD, RBX, RCX, 4, 8)),
                        op(INC, RDX), op(LEA, RAX, new AsmMemory(AsmOperandSize.QWORD, RBX, RCX, 4, 8))),
                "constant-fold", program(op(MOV, RAX, new AsmImmediate(7)), op(ADD, RAX, new AsmImmediate(9)), overwrite),
                "lea", program(op(MOV, RAX, RBX), op(SUB, RAX, new AsmImmediate(17)), overwrite),
                "zero", program(op(MOV, EAX, new AsmImmediate(0)), overwrite),
                "identity", program(op(OR, RAX, new AsmImmediate(0)), overwrite));
        for (final var entry : cases.entrySet()) {
            final var original = entry.getValue();
            final var optimized = AsmOptimizer.optimize(original);
            assertNotSame(original, optimized, entry.getKey());
            for (final long seed : List.of(17L, 234L)) {
                final var regression = new AsmRegression(entry.getKey(), seed, LIMITS, AsmEmulator.State.random(seed),
                        original, optimized);
                final var result = runner.check(regression, Path.of("build", "regressions"));
                assertEquals(ProgramRunner.windows64() ? ProgramRunner.Backend.WIN64 : ProgramRunner.Backend.EMULATOR,
                        result.backend(), entry.getKey());
            }
        }
    }

    @Test
    @Tag("native")
    void fallbackAndNegativeControl() throws Exception {
        final var runner = new ProgramRunner(temp, Duration.ofSeconds(15));
        for (final var mode : List.of(AsmMode.BITS16, AsmMode.BITS32)) {
            final var target = new AsmTarget(mode, Set.of());
            final var before = new AsmSequence(target, List.of(op(MOV, AX, AX), op(INC, BX))).program();
            final var regression = new AsmRegression("self-move", 42, LIMITS, AsmEmulator.State.random(42),
                    before, AsmOptimizer.optimize(before));
            assertEquals(ProgramRunner.Backend.EMULATOR, runner.check(regression, temp).backend());
        }
        final var memory = new AsmMemory(AsmOperandSize.DWORD, RDI, 0);
        final var store = program(op(MOV, memory, EAX), op(MOV, RDX, RDX), op(RET));
        final var input = AsmEmulator.State.random(123);
        final var observations = new AsmObservations(Set.of(EAX), Set.of(Flag.DF),
                List.of(new AsmObservations.Range(input.registers().get(RDI.index()), 4)), true, true);
        final var writes = new AsmRegression("store", 123, LIMITS, input, store, AsmOptimizer.optimize(store),
                Optional.of(observations));
        assertEquals(ProgramRunner.Backend.EMULATOR, runner.check(writes, temp).backend());
        final var negative = test(program(op(CLD)), program(op(STD)),
                new AsmObservations(Set.of(), Set.of(Flag.DF), List.of(), true, true));
        final var error = assertThrows(AssertionError.class, () -> runner.check(negative, temp));
        assertTrue(error.getMessage().contains("DF"), error.getMessage());
        try (final var files = Files.list(temp)) {
            final var saved = files.filter(p -> p.toString().endsWith(".properties")).findFirst().orElseThrow();
            assertEquals(negative.replay().difference(), AsmRegression.load(saved).replay().difference());
        }
    }

    @Test
    void executionFailuresAreDistinct() throws Exception {
        final var runner = new ProgramRunner(temp, Duration.ofSeconds(15));
        final var limit = new AsmRegression("limit", 0, new AsmFlow.Limits(0, 1), AsmEmulator.State.random(0),
                program(op(NOP)), program(op(NOP)));
        assertEquals(ProgramRunner.Failure.TIMEOUT,
                assertThrows(ProgramRunner.RunFailure.class, () -> runner.run(limit)).failure);
        assertEquals(ProgramRunner.Failure.ENVIRONMENT, assertThrows(ProgramRunner.RunFailure.class,
                () -> runner.command(false, temp.resolve("missing-tool").toString())).failure);
        final var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        assertEquals(ProgramRunner.Failure.PROGRAM, assertThrows(ProgramRunner.RunFailure.class,
                () -> runner.command(true, java, "-invalid-option")).failure);
        final var quick = new ProgramRunner(temp, Duration.ofMillis(200));
        final var classes = Path.of(Sleeper.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertEquals(ProgramRunner.Failure.TIMEOUT, assertThrows(ProgramRunner.RunFailure.class,
                () -> quick.command(true, java, "-cp", classes.toString(), Sleeper.class.getName())).failure);
    }

    public static final class Sleeper {
        public static void main(final String[] args) throws InterruptedException {
            Thread.sleep(30_000);
        }
    }
}

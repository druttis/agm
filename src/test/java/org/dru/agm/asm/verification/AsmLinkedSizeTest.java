package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.source.*;
import org.dru.agm.asm.source.AsmNasmParser.FunctionRange;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Tag("optional")
@EnabledIfEnvironmentVariable(named = "AGM_CRINKLER", matches = ".+")
class AsmLinkedSizeTest {
    @TempDir Path temp;

    private static Path sdk() throws IOException {
        final var override = System.getenv("AGM_SDK_X86");
        if (override != null) return Path.of(override);
        final var root = Path.of(System.getenv("ProgramFiles(x86)"), "Windows Kits", "10", "Lib");
        try (final var versions = Files.list(root)) {
            return versions.map(v -> v.resolve("um/x86")).filter(v -> Files.isRegularFile(v.resolve("kernel32.lib")))
                    .max(Comparator.naturalOrder()).orElseThrow();
        }
    }

    private AsmLinkedSize.Tools tools(final String extra, final int repetitions) throws Exception {
        Files.writeString(temp.resolve("start.asm"), """
                global _start
                extern _ExitProcess@4
                extern _sample
                section .text
                _start:
                    mov eax,17
                    mov ecx,3
                    call _sample
                    %s
                    push eax
                    call _ExitProcess@4
                """.formatted(extra));
        final var builder = new ProcessBuilder(System.getenv().getOrDefault("NASM_EXE", "nasm"),
                "-f", "win32", "-Werror", "start.asm", "-o", "start.obj").directory(temp.toFile()).inheritIO();
        builder.environment().remove("NASMENV");
        final var process = builder.start();
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        return AsmLinkedSize.Tools.crinkler(Path.of(NativeReference.linker()),
                Path.of(System.getenv("AGM_CRINKLER")), temp.resolve("start.obj"), sdk(), repetitions);
    }

    private AsmLinkedSize measure(final String body, final boolean shared, final int expected) throws Exception {
        final var tools = tools("", 3);
        final var text = shared ? "global _sample,other\n_sample:\n" + body + "ret\nother:\n" + body + "ret\n"
                : "global _sample\n_sample:\n" + body + "ret\n";
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("code.asm"), text));
        final var target = new AsmTarget(AsmMode.BITS32, Set.of());
        final var flat = AsmNasmParser.parse(input, target).program();
        final var regs = new ArrayList<>(Collections.nCopies(16, 0L));
        regs.set(AsmRegister.EAX.index(), 17L);
        regs.set(AsmRegister.ECX.index(), 3L);
        final var execution = AsmEmulator.run(new AsmFlow(flat), new AsmEmulator.State(regs, Map.of()),
                new AsmFlow.Limits(64, 4));
        assertFalse(execution.inconclusive());
        final var functions = shared ? List.of(new FunctionRange("_sample", "other"), new FunctionRange("other", null))
                : List.of(new FunctionRange("_sample", null));
        final var program = AsmNasmParser.parse(input, target, functions).requireFunctions();
        final int value = execution.state().registers().get(AsmRegister.EAX.index()).intValue();
        assertEquals(expected, value);
        if (!shared) {
            final var once = new AsmLinkedSize.Tools(tools.plain(), tools.packed(), 1, 15);
            final var rejected = AsmLinkedSize.search(program, AsmNasmFormat.WIN32, 1, Set.of(), Optional.empty(),
                    once, temp, value + 1);
            assertTrue(rejected.executable().isEmpty());
            assertEquals(1, rejected.measurements().size());
            assertEquals(AsmLinkedSize.Status.MISMATCH, rejected.measurements().getFirst().runs().getFirst().status());
        }
        final var result = AsmLinkedSize.search(program, AsmNasmFormat.WIN32, 1, Set.of(), Optional.empty(),
                tools, temp, value);
        System.out.println(result.measurements());
        assertTrue(result.executable().isPresent(), result.measurements().toString());
        assertEquals(2, result.measurements().size(), result.objectSearch().trials().toString());
        for (final var measurement : result.measurements()) {
            assertTrue(measurement.accepted(), measurement.toString());
            assertEquals(3, measurement.runs().size());
            assertEquals(measurement.sizes().getMax(), measurement.sizes().getMin());
            assertEquals(1, measurement.runs().stream().map(AsmLinkedSize.Run::plainBytes).distinct().count());
        }
        return result;
    }

    @Test
    void compareGoalsOnIndependentPrograms() throws Exception {
        final var tools = tools("", 1);
        for (final boolean shared : List.of(true, false)) {
            final var suffix = "add eax,ecx\n".repeat(6);
            final var text = shared ? "global _sample,other\n_sample:\n" + suffix + "ret\nother:\n" + suffix + "ret\n"
                    : "global _sample\n_sample: add eax,ecx\nmov eax,eax\nadd eax,ecx\nret\n";
            final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("code.asm"), text));
            final var ranges = shared ? List.of(new FunctionRange("_sample", "other"), new FunctionRange("other", null))
                    : List.of(new FunctionRange("_sample", null));
            final var p = AsmNasmParser.parse(input, new AsmTarget(AsmMode.BITS32, Set.of()), ranges).requireFunctions();
            for (final var goal : List.of(AsmOptimizationGoal.SIZE, AsmOptimizationGoal.COMPRESSED_SIZE)) {
                final var result = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, goal,
                        new AsmCompressedSize.Options(1, 2), tools, temp, shared ? 35 : 23);
                System.out.println(result.summary() + " agreement=" + result.agreement());
                assertEquals(2, result.runs());
                assertTrue(result.agreement().isPresent());
                assertTrue(result.linked().measurements().stream().allMatch(AsmLinkedSize.Measurement::accepted));
                assertEquals(shared && goal == AsmOptimizationGoal.COMPRESSED_SIZE, result.linked().selected().equals("original"));
            }
        }
    }

    private static AsmProgramNode ruleProgram() {
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("rules.asm"), """
                global _sample,_a,_b,_c,_d
                _sample:
                    add eax,ecx
                    mov esi,7
                    add eax,esi
                    mov esi,0
                    mov edx,0
                    jmp large
                large: add eax,1
                    jmp small
                small: ret
                section .one data align=4
                _a: dd 11,22
                _b: dd 3
                section .two data align=4
                _c: dd 5
                _d: dd 7
                """));
        return AsmNasmParser.parse(input, new AsmTarget(AsmMode.BITS32, Set.of())).program();
    }

    private AsmLinkedSize.Tools ruleTools(final int repetitions) throws Exception {
        return tools("extern _a,_b,_c,_d\nadd eax,[_a]\nsub eax,[_b]\nadd eax,[_c]\nsub eax,[_d]", repetitions);
    }

    @Test
    void annealingBenchmark() throws Exception {
        final var p = ruleProgram();
        final var symbols = p.symbols().symbols();
        final var movable = Set.of(symbols.get("_a"), symbols.get("_b"), symbols.get("_c"), symbols.get("_d"));
        final var tools = ruleTools(3);
        for (final long seed : List.of(0L, 17L, 47L, 97L)) {
            final var strategy = seed == 0 ? AsmAnnealing.Strategy.SWEEP : AsmAnnealing.Strategy.ANNEAL;
            final var result = AsmAnnealing.search(p, AsmNasmFormat.WIN32, movable, strategy,
                    new AsmAnnealing.Budget(seed, 48, 21, Duration.ofMinutes(2)), tools, temp, 34, () -> false);
            System.out.println("Phase47 " + result.summary());
            assertEquals(21, result.links(), result::summary);
            final var best = result.best().orElseThrow();
            assertTrue(best.accepted());
            final var dir = result.directory();
            assertEquals(-1L, Files.mismatch(dir.resolve("best.asm"), best.runs().getFirst().directory().resolve("code.asm")));
            assertTrue(Files.readString(dir.resolve("search.log")).contains(result.summary()));
            final long baseline = result.reference().orElseThrow().sizes().getMin();
            assertTrue(best.sizes().getMax() < baseline || result.program() == p);
        }
    }

    @Test
    void annealingStopsAndReusesMeasurements() throws Exception {
        final var p = ruleProgram();
        final var tools = ruleTools(1);
        final var budget = new AsmAnnealing.Budget(47, 12, 16, Duration.ofMinutes(1));
        final var strategy = AsmAnnealing.Strategy.ANNEAL;
        final var format = AsmNasmFormat.WIN32;
        final var failed = AsmAnnealing.search(p, format, Set.of(), strategy, budget, tools, temp, 35, () -> false);
        assertEquals(AsmAnnealing.Stop.REFERENCE_FAILED, failed.stop());
        assertTrue(failed.best().isEmpty());
        assertSame(p, failed.program());
        final var cancel = new java.util.concurrent.atomic.AtomicInteger();
        final var stopped = AsmAnnealing.search(p, format, Set.of(), strategy, budget, tools, temp, 34,
                () -> cancel.incrementAndGet() > 2);
        assertEquals(AsmAnnealing.Stop.CANCELLED, stopped.stop());
        assertEquals(1, stopped.links());
        assertSame(p, stopped.program());
        assertEquals(stopped.reference(), stopped.best());
        final var empty = AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(
                Path.of("empty.asm"), "global _sample\n_sample: ret\n")), p.target()).program();
        final var basic = tools("", 1);
        final var unsupported = AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(
                Path.of("unsupported.asm"), "global _sample\n_sample: movzx eax,al\nmov edx,3\nret\n")), p.target()).program();
        final var rejected = AsmAnnealing.search(unsupported, format, Set.of(), AsmAnnealing.Strategy.SWEEP,
                budget, basic, temp, 17, () -> false);
        assertTrue(rejected.trace().stream().anyMatch(line -> line.contains("INCONCLUSIVE") && line.contains("MOVZX")));
        assertEquals(1, rejected.links());
        assertSame(unsupported, rejected.program());
        final var cached = AsmAnnealing.search(empty, format, Set.of(), strategy, budget, basic, temp, 17, () -> false);
        assertEquals(AsmAnnealing.Stop.CANDIDATES, cached.stop());
        assertEquals(1, cached.links());
        assertEquals(12, cached.hits());
        final var rerun = AsmAnnealing.search(empty, format, Set.of(), strategy, budget, basic, temp, 17, () -> false);
        assertEquals(cached.trace().stream().filter(s -> s.contains("accept=")).toList(),
                rerun.trace().stream().filter(s -> s.contains("accept=")).toList());
    }

    @Test
    void compareCompressionRules() throws Exception {
        final var p = ruleProgram();
        final var symbols = p.symbols().symbols();
        final var movable = Set.of(symbols.get("_a"), symbols.get("_b"), symbols.get("_c"), symbols.get("_d"));
        final var tools = ruleTools(3);
        for (final var rule : AsmCompressedSize.Rules.values()) {
            if (rule == AsmCompressedSize.Rules.ALL) continue;
            final var options = new AsmCompressedSize.Options(1, 6, Set.of(), Optional.empty(), movable, false, rule);
            final var result = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.COMPRESSED_SIZE,
                    options, tools, temp, 34);
            System.out.println("Rule " + rule + " " + result.summary());
            assertEquals(2, result.linked().measurements().size(), result::summary);
            assertEquals(6, result.runs());
            verifySelection(result);
        }
    }

    @Test
    void compareInstructionOrderAndRegisters() throws Exception {
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("order.asm"), """
                global _sample
                _sample:
                    mov edx,17
                    mov ecx,3
                    lea eax,[edx+ecx*2]
                    mov ecx,0
                    mov edx,0
                    ret
                """));
        final var p = AsmNasmParser.parse(input, new AsmTarget(AsmMode.BITS32, Set.of())).program();
        final var result = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.COMPRESSED_SIZE,
                new AsmCompressedSize.Options(24, 8), tools("", 1), temp, 23);
        System.out.println("Order experiment " + result.summary());
        assertTrue(result.ranking().stream().anyMatch(e -> e.path().contains("order-value")));
        assertTrue(result.ranking().stream().anyMatch(e -> e.path().contains("swap-ECX-EDX")));
        verifySelection(result);
    }

    @Test
    void compareSuffixes() throws Exception {
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("suffix.asm"), """
                global _sample,_a,_b,_c
                section .text
                _sample: ret
                section .data data align=4
                _a: dd 258
                _b: dd 3
                _c: dd 516
                """));
        final var p = AsmNasmParser.parse(input, new AsmTarget(AsmMode.BITS32, Set.of())).program();
        final var symbols = p.symbols().symbols();
        final var options = new AsmCompressedSize.Options(8, 5, Set.of(), Optional.empty(),
                Set.of(symbols.get("_a"), symbols.get("_b"), symbols.get("_c")), false);
        final var tools = tools("extern _a,_b,_c\nadd eax,[_a]\nsub eax,[_b]\nadd eax,[_c]", 1);
        final var result = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.COMPRESSED_SIZE,
                options, tools, temp, 788);
        System.out.println("Suffix experiment " + result.summary());
        assertTrue(result.linked().measurements().stream().anyMatch(m -> m.path().endsWith("/suffix-data")));
        verifySelection(result);
    }

    private static void verifySelection(final AsmCompressedSize result) throws IOException {
        final var measured = result.linked().measurements();
        assertTrue(measured.stream().allMatch(AsmLinkedSize.Measurement::accepted), result::summary);
        assertEquals(result.ranking().stream().limit(measured.size()).map(AsmCompressedSize.Estimate::path).toList(),
                measured.stream().map(AsmLinkedSize.Measurement::path).toList());
        final long best = measured.stream().mapToLong(m -> m.sizes().getMax()).min().orElseThrow();
        assertEquals(best, Files.size(result.linked().executable().orElseThrow()));
        if (best == measured.getFirst().sizes().getMin()) assertEquals("original", result.linked().selected());
    }

    @Test
    void compareShortlistWithBranchAndConstants() throws Exception {
        final var tools = tools("", 1);
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("branches.asm"), """
                global _sample,cold,hot
                _sample: jmp hot
                cold: mov eax,42
                ret
                hot: mov eax,7
                mov edx,7
                or eax,eax
                add eax,ecx
                ret
                """));
        final var p = AsmNasmParser.parse(input, new AsmTarget(AsmMode.BITS32, Set.of())).program();
        final var options = new AsmCompressedSize.Options(16, 4);
        final var size = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.SIZE,
                options, tools, temp, 10);
        System.out.println(size.summary());
        assertTrue(size.linked().measurements().stream().allMatch(AsmLinkedSize.Measurement::accepted));
        assertEquals(size.linked().objectSearch().selected().bytes(), size.linked().measurements().stream()
                .mapToLong(AsmLinkedSize.Measurement::objectBytes).min().orElseThrow());
        final var result = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.COMPRESSED_SIZE,
                options, tools, temp, 10);
        System.out.println(result.summary() + " agreement=" + result.agreement());
        assertEquals(4, result.runs());
        assertTrue(result.ranking().size() > result.runs(), result.ranking().toString());
        assertEquals(result.ranking().stream().limit(4).map(AsmCompressedSize.Estimate::path).toList(),
                result.linked().measurements().stream().map(AsmLinkedSize.Measurement::path).toList());
        assertTrue(result.linked().measurements().stream().allMatch(AsmLinkedSize.Measurement::accepted));
        assertTrue(result.linked().objectSearch().trials().stream().anyMatch(t ->
                t.verification().result() == AsmSymbolic.Result.DIFFERENT));
        assertTrue(result.linked().measurements().getFirst().sizes().getMin() >=
                Files.size(result.linked().executable().orElseThrow()));
    }

    @Test
    void layoutDependencyBlocksObjectReordering() throws Exception {
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("fixed.asm"),
                "global _sample\n_sample: mov edx,_sample\nret\n"));
        final var p = AsmNasmParser.parse(input, new AsmTarget(AsmMode.BITS32, Set.of())).program();
        final var options = new AsmCompressedSize.Options(8, 3, Set.of(), Optional.empty(), Set.of(), true);
        final var result = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.COMPRESSED_SIZE,
                options, tools("", 1), temp, 17);
        assertEquals(1, result.runs());
        assertEquals(1, result.ranking().size());
        assertTrue(result.summary().contains("INCONCLUSIVE"));
        assertTrue(result.linked().executable().isPresent());
    }

    @Test
    void compareLayoutsWithRelocatedDataAndObjectOrder() throws Exception {
        final var tools = tools("extern _high,_low\nadd eax,[_high]\nsub eax,[_low]", 1);
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("layout.asm"), """
                global _sample,_high,_low
                section .text
                _sample: ret
                section .data data align=4
                _high: dd 9
                _low: dd 2
                """));
        final var p = AsmNasmParser.parse(input, new AsmTarget(AsmMode.BITS32, Set.of())).program();
        final var symbols = p.symbols().symbols();
        final var options = new AsmCompressedSize.Options(4, 6, Set.of(), Optional.empty(),
                Set.of(symbols.get("_high"), symbols.get("_low")), true);
        final var result = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.COMPRESSED_SIZE,
                options, tools, temp, 24);
        System.out.println(result.summary());
        assertEquals(6, result.runs(), result.linked().objectSearch().trials().toString());
        assertTrue(result.linked().measurements().stream().allMatch(AsmLinkedSize.Measurement::accepted));
        assertTrue(result.linked().measurements().stream().anyMatch(m -> m.path().contains("split-data/reordered")));
        final var command = new ArrayList<>(tools.packed());
        command.add(1, "/ORDERTRIES:4");
        final var auto = new AsmLinkedSize.Tools(tools.plain(), command, 1, tools.timeoutSeconds());
        final var reordered = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.COMPRESSED_SIZE,
                options, auto, temp, 24);
        System.out.println("ORDERTRIES=4 " + reordered.summary());
        assertEquals(result.ranking(), reordered.ranking());
        assertEquals(6, reordered.runs());
        assertTrue(reordered.linked().measurements().stream().allMatch(AsmLinkedSize.Measurement::accepted));
        final var blocked = AsmCompressedSize.search(p, AsmNasmFormat.WIN32, AsmOptimizationGoal.COMPRESSED_SIZE,
                new AsmCompressedSize.Options(4, 1), tools, temp, 25);
        assertEquals(1, blocked.runs());
        assertTrue(blocked.linked().executable().isEmpty());
        assertEquals(1, blocked.ranking().size());
    }

    @Test
    void repeatedCodeCanCompressBetterThanSharedTail() throws Exception {
        final var result = measure("add eax,ecx\n".repeat(6), true, 35);
        final var a = result.measurements().getFirst();
        final var b = result.measurements().getLast();
        assertTrue(a.objectBytes() > b.objectBytes());
        assertTrue(a.sizes().getMax() < b.sizes().getMin());
        assertEquals("original", result.selected());
    }

    @Test
    void removeRedundantMove() throws Exception {
        final var result = measure("add eax,ecx\nmov eax,eax\nadd eax,ecx\n", false, 23);
        assertNotEquals("original", result.selected());
        assertTrue(Files.size(result.executable().orElseThrow()) < result.measurements().getFirst().sizes().getMin());
    }
}

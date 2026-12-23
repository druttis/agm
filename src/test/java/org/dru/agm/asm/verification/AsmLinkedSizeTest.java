package org.dru.agm.asm.verification;

import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.optimization.AsmLinkedSize;
import org.dru.agm.asm.source.*;
import org.dru.agm.asm.source.AsmNasmParser.FunctionRange;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.*;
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

    private AsmLinkedSize measure(final String body, final boolean shared, final int expected) throws Exception {
        Files.writeString(temp.resolve("start.asm"), """
                global _start
                extern _ExitProcess@4
                extern _sample
                section .text
                _start:
                    mov eax,17
                    mov ecx,3
                    call _sample
                    push eax
                    call _ExitProcess@4
                """);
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
        final var tools = AsmLinkedSize.Tools.crinkler(Path.of(NativeReference.linker()),
                Path.of(System.getenv("AGM_CRINKLER")), temp.resolve("start.obj"), sdk(), 3);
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

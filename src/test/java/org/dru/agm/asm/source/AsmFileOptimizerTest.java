package org.dru.agm.asm.source;

import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class AsmFileOptimizerTest {
    @TempDir Path dir;

    private static AsmFileOptimizer optimizer() {
        return new AsmFileOptimizer(new AsmTarget(AsmMode.BITS32, Set.of()), AsmNasmFormat.WIN32,
                new AsmPreprocessorVisitor.Options(Map.of(), List.of()), AsmSourceOptimizer.Output.PRESERVE,
                AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE);
    }

    private static String cli(final int expected, final String... args) {
        final var data = new ByteArrayOutputStream();
        try (final var out = new PrintStream(data)) {
            final int status = AsmCli.run(args, out, out);
            assertEquals(expected, status, data.toString());
        }
        return data.toString();
    }

    @Test
    void compressedSizeArguments() {
        assertTrue(cli(0, "--help").contains("--goal size|speed|balanced|compressed-size"));
        assertTrue(cli(1, "input.asm", "--goal", "compressed-size").contains("--startup"));
        assertTrue(cli(1, "input.asm", "--goal", "compressed-size", "--format", "win64").contains("Win32"));
        assertTrue(cli(1, "input.asm", "--goal", "compressed-size", "--in-place").contains("separate"));
        assertTrue(cli(1, "input.asm", "--goal", "size", "--budget", "2").contains("compressed-size"));
        for (final var flag : List.of("--budget", "--candidates"))
            assertTrue(cli(1, "input.asm", "--goal", "compressed-size", "--startup", "start.obj",
                    "--crinkler", "tool.exe", flag, "0").contains("positive"));
    }

    @Test
    @Tag("optional")
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "AGM_CRINKLER", matches = ".+")
    void crinklerCli() throws Exception {
        final var startup = dir.resolve("play test.obj");
        final var stub = Files.writeString(dir.resolve("play.asm"), """
                global _start
                extern _sample, _ExitProcess@4
                section .text
                _start:
                    call _sample
                    push eax
                    call _ExitProcess@4
                """);
        final var nasm = new ProcessBuilder(System.getenv().getOrDefault("NASM_EXE", "nasm"),
                "-f", "win32", stub.toString(), "-o", startup.toString()).inheritIO().start();
        assertEquals(0, nasm.waitFor());
        final var source = Files.writeString(dir.resolve("code.asm"), """
                global _sample
                _sample:
                    add eax, ecx
                    mov eax, eax
                    add eax, ecx
                    ret
                """);
        final var exe = dir.resolve("player.exe");
        final var linker = System.getenv("AGM_CRINKLER");
        final var preview = cli(0, source.toString(), "--goal", "compressed-size", "--crinkler", linker,
                "--startup", startup.toString(), "--candidates", "32", "--budget", "1", "--preview", "-o", exe.toString());
        assertTrue(preview.contains("links=1 ") && preview.contains("selected=original"), preview);
        assertFalse(Files.exists(exe));
        final var report = cli(0, source.toString(), "--goal", "compressed-size", "--crinkler", linker,
                "--startup", startup.toString(), "--budget", "2", "-o", exe.toString());
        System.out.println(report);
        assertTrue(report.contains("links=2 ") && report.contains("proof=module"), report);
        final var bytes = Files.readAllBytes(exe);
        assertEquals('M', bytes[0]);
        assertEquals('Z', bytes[1]);
        assertTrue(report.contains(" -> " + bytes.length + " saved="), report);
        cli(1, source.toString(), "--goal", "compressed-size", "--crinkler", linker,
                "--startup", startup.toString(), "--entry", "absent", "-o", exe.toString());
        assertArrayEquals(bytes, Files.readAllBytes(exe));
        cli(0, source.toString(), "--goal", "compressed-size", "--crinkler", linker,
                "--startup", startup.toString(), "--budget", "1");
        assertTrue(Files.readString(dir.resolve("code.optimized.asm")).contains("mov eax, eax"));
        assertTrue(Files.readString(source).contains("mov eax, eax"));
        Files.writeString(source, "global _sample\n_sample: fld1\nftst\nret\n");
        final var restricted = cli(0, source.toString(), "--features", "x87", "--goal", "compressed-size",
                "--crinkler", linker, "--startup", startup.toString(), "--relocatable-code", "--preview");
        assertTrue(restricted.contains("INCONCLUSIVE") && restricted.contains("selected=original links=1"), restricted);
        assertTrue(Files.readString(dir.resolve("code.optimized.asm")).contains("mov eax, eax"));
    }

    @Test
    void counterexampleCannotBePublished() throws IOException {
        final var base = optimizer();
        final var strict = new AsmFileOptimizer(base.target(), base.format(), base.options(), base.output(),
                base.goal(), base.cpu(), null, true);
        final var input = Files.writeString(dir.resolve("input.asm"), "cld\nret\n");
        final var out = Files.writeString(dir.resolve("output.asm"), "keep");
        final var original = AsmPreprocessorVisitor.process(AsmSourceFile.read(input), strict.options());
        final var changed = AsmSourceFile.parse(input, "std\nret\n");
        final var proof = AsmVerification.check(
                AsmNasmParser.parse(original.expansion(), strict.target()).program(),
                AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(changed), strict.target()).program(),
                new AsmFlow.Limits(8, 2));
        assertEquals(AsmVerification.Verdict.COUNTEREXAMPLE, proof.verdict());
        final var cost = new AsmOptimizationSearch.Cost(2, 2);
        for (final var path : List.of(input, out)) {
            final var report = new AsmFileOptimizer.Report(path, false, cost, cost, "", proof, List.of());
            final var error = assertThrows(IOException.class,
                    () -> strict.saveVerified(original, report, changed.bytes(), true, path.equals(input)));
            assertTrue(error.getMessage().contains("COUNTEREXAMPLE"));
        }
        assertEquals("cld\nret\n", Files.readString(input));
        assertEquals("keep", Files.readString(out));
    }

    @Test
    void strictPolicy() {
        final var base = optimizer();
        final var strict = new AsmFileOptimizer(base.target(), base.format(), base.options(), base.output(),
                base.goal(), base.cpu(), null, true);
        for (final var verdict : AsmVerification.Verdict.values()) {
            assertEquals(verdict != AsmVerification.Verdict.PROVED, strict.rejects(verdict, true));
            assertEquals(verdict == AsmVerification.Verdict.COUNTEREXAMPLE, base.rejects(verdict, true));
            assertEquals(base.rejects(verdict, true), strict.rejects(verdict, false));
        }
    }

    @Test
    @Tag("native")
    void strictSaveAndPreview() throws IOException {
        final var text = "extern helper\nglobal entry\nentry:\n  mov eax,eax\n  call helper\n  ret\n";
        final var input = Files.writeString(dir.resolve("strict.asm"), text);
        final var output = Files.writeString(dir.resolve("result.asm"), "keep");
        final var file = input.toString();
        final var preview = cli(0, file, "--strict", "--preview", "--output-mode", "expanded");
        assertTrue(preview.contains("save blocked"), preview);
        assertTrue(cli(1, file, "--strict", "--output-mode", "expanded", "-o", output.toString())
                .contains("INCONCLUSIVE"));
        cli(1, file, "--strict", "--output-mode", "expanded", "--in-place");
        assertEquals(text, Files.readString(input));
        assertEquals("keep", Files.readString(output));
        Files.writeString(input, "global entry\nentry:\n  mov eax,eax\n  ret\n");
        assertTrue(cli(0, file, "--strict", "--output-mode", "expanded", "-o", output.toString())
                .contains("PROVED"));
        assertFalse(Files.readString(output).contains("mov"));
        Files.writeString(input, "mov eax,eax\nret\n");
        assertTrue(cli(0, file, "--strict", "--goal", "size", "-o", output.toString()).contains("PROVED"));
        assertEquals("ret", Files.readString(output).strip());
    }

    @Test
    void rejectsAliasesAndInvalidOptions() throws IOException {
        final var input = Files.writeString(dir.resolve("main.asm"), "ret\n");
        final var file = input.toString();
        assertTrue(cli(1, file, "-o", file).contains("--in-place"));
        cli(1, file, "--in-place", "-o", dir.resolve("other.asm").toString());
        cli(1, file, "--bits", "64", "--format", "win32");
        cli(1, file, "--goal", "wrong");
        cli(1, file, "--unknown");
        assertTrue(cli(0, "--help").contains("--preview"));
        assertEquals("ret\n", Files.readString(input));
    }

    @Test
    @Tag("native")
    void previewSaveAndAtomicReplacement() throws IOException {
        final var text = "bits 32\r\n  mov eax,eax  ; keep\r\n  add eax,1\r\n  ret\r\n";
        final var input = Files.writeString(dir.resolve("my file.asm"), text);
        final var expected = text.replace("mov eax,eax", "");
        final var optimizer = optimizer();
        final var preview = optimizer.preview(input, null);
        assertFalse(preview.saved());
        assertEquals(dir.resolve("my file.optimized.asm"), preview.destination());
        assertFalse(Files.exists(preview.destination()));
        assertEquals(text, Files.readString(input));
        assertEquals(2, preview.before().bytes() - preview.after().bytes());
        assertTrue(preview.diff().contains("-  mov eax,eax  ; keep"));
        assertTrue(preview.diff().contains("+    ; keep"));
        assertEquals(AsmVerification.Verdict.PROVED, preview.verification().verdict());
        final var saved = optimizer.save(input, null);
        assertTrue(saved.saved());
        assertEquals(expected, Files.readString(saved.destination()));
        assertEquals(text, Files.readString(input));
        assertTrue(cli(0, input.toString(), "--in-place", "--preview").startsWith("Preview " + input + "\n"));
        assertEquals(text, Files.readString(input));
        cli(0, input.toString(), "--in-place");
        assertEquals(expected, Files.readString(input));
    }

    @Test
    @Tag("native")
    void includesMacrosDefinitionsAndBothOutputs() throws IOException {
        final var includes = Files.createDirectory(dir.resolve("include path"));
        final var macro = """
                %macro copy 2
                    mov %1, %2
                %endmacro
                """;
        final var inc = Files.writeString(includes.resolve("common.inc"), macro);
        final var text = """
                bits 32
                %include "common.inc"
                copy eax,eax ; keep when preserving
                copy ecx,ebx
                %ifdef FAST
                    add eax,7
                %else
                    sub eax,2
                %endif
                ret
                """;
        final var path = Files.writeString(dir.resolve("example.asm"), text);
        final var out = Files.writeString(dir.resolve("result.asm"), "sentinel");
        final var preview = cli(0, path.toString(), "--preview", "-o", out.toString(), "-I" + includes,
                "-DFAST", "--goal", "balanced", "--cpu", "zen5");
        assertTrue(preview.contains("Skipped"), preview);
        assertTrue(preview.contains("estimated cycles"));
        assertEquals("sentinel", Files.readString(out));
        for (final boolean fast : List.of(true, false)) {
            final var args = new ArrayList<>(List.of(path.toString(), "-I", includes.toString(), "--output",
                    out.toString(), "--features", "sse2,x87", "--format", "win32", "--bits", "32",
                    "--output-mode", "expanded", "--goal", "size"));
            if (fast) args.addAll(List.of("--define", "FAST=1"));
            assertTrue(cli(0, args.toArray(String[]::new)).contains("PROVED"));
            final var standalone = Files.readString(out);
            assertFalse(standalone.contains("%"));
            assertFalse(standalone.contains("mov eax, eax"));
            assertTrue(standalone.contains(fast ? "add eax, 7" : "sub eax, 2"));
        }
        cli(1, path.toString(), "-I" + includes, "-o", inc.toString());
        assertEquals(macro, Files.readString(inc));
        assertEquals(text, Files.readString(path));
    }

    @Test
    @Tag("native")
    void formatsAndFeatureChecks() throws IOException {
        final var input = dir.resolve("file.asm");
        final var out = dir.resolve("out.asm");
        Files.writeString(input, "mov ax,ax\nret\n");
        cli(0, input.toString(), "-o", out.toString(), "--bits", "16", "--format", "bin");
        assertEquals("\nret\n", Files.readString(out));
        Files.writeString(input, "bits 64\naddpd xmm0,xmm1\nret\n");
        cli(1, input.toString(), "-o", out.toString(), "--bits", "64");
        assertEquals("\nret\n", Files.readString(out));
        final var report = cli(0, input.toString(), "-o", out.toString(), "--format", "win64",
                "--features", "sse2", "--goal", "speed");
        assertTrue(report.contains("INCONCLUSIVE"));
        assertEquals(Files.readString(input), Files.readString(out));
    }

    @Test
    @Tag("native")
    void failureLeavesBothFilesUntouched() throws IOException {
        final var input = dir.resolve("main.asm");
        final var out = Files.writeString(dir.resolve("existing.asm"), "unchanged");
        for (final var invalid : List.of("unknown eax\n", "%include \"absent.inc\"\n", "db 300\n")) {
            Files.writeString(input, invalid);
            final var message = cli(1, input.toString(), "-o", out.toString());
            if (invalid.startsWith("db")) assertTrue(message.contains("NASM failed"), message);
            cli(1, input.toString(), "--in-place");
            assertEquals(invalid, Files.readString(input));
            assertEquals("unchanged", Files.readString(out));
        }
    }

    @Test
    @Tag("native")
    void rejectDefinitionThatReinterpretsNewInstruction() throws IOException {
        final var text = "mov eax,0\nadd ebx,1\nret\n";
        final var input = Files.writeString(dir.resolve("in.asm"), text);
        final var out = Files.writeString(dir.resolve("out.asm"), "keep");
        for (final var args : List.of(List.of("-o", out.toString()), List.of("--in-place"))) {
            final var command = new ArrayList<>(args);
            command.addAll(List.of(input.toString(), "--output-mode", "expanded", "-Dxor=or"));
            assertTrue(cli(1, command.toArray(String[]::new)).contains("change the expansion"));
            assertEquals(text, Files.readString(input));
            assertEquals("keep", Files.readString(out));
        }
    }

    @Test
    @Tag("native")
    void relocatedOutputCannotSilentlyPickAnotherInclude() throws IOException {
        final var other = Files.createDirectory(dir.resolve("other"));
        final var file = Files.writeString(dir.resolve("in.asm"), "%include \"values.inc\"\nret\n");
        Files.writeString(dir.resolve("values.inc"), "add eax,1\n");
        Files.writeString(other.resolve("values.inc"), "add eax,2\n");
        final var out = Files.writeString(other.resolve("out.asm"), "old");
        assertThrows(IOException.class, () -> optimizer().save(file, out));
        assertEquals("old", Files.readString(out));
        assertEquals("%include \"values.inc\"\nret\n", Files.readString(file));
    }
}

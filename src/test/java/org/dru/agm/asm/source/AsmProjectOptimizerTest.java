package org.dru.agm.asm.source;

import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class AsmProjectOptimizerTest {
    @TempDir Path root;

    private Path write(final String name, final String text) throws IOException {
        final var file = root.resolve(name);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    @Test
    void configuration() {
        final var project = AsmProject.parse("format win64\nfeatures avx2, x87\ndefine MAX=4\nmodule b.asm\nmodule a.asm");
        assertEquals(AsmMode.BITS64, project.target().mode());
        assertEquals("4", project.definitions().get("MAX"));
        assertEquals(List.of(Path.of("b.asm"), Path.of("a.asm")), project.modules());
        for (final var invalid : List.of("format bin", "module a.asm", "module ../x.asm", "include ../",
                "format win32\nformat win64", "unknown option", "strict no", "goal speed\nrelocatable-code"))
            assertThrows(IllegalArgumentException.class, () -> AsmProject.parse("module a.asm\n" + invalid), invalid);
    }

    @Test
    void linkageFailures() throws IOException {
        final var project = write("project.agm", "module a.asm\nmodule b.asm");
        write("a.asm", "global start\nstart: ret\n");
        write("b.asm", "global start\nstart: ret\n");
        assertTrue(assertThrows(IOException.class, () -> AsmProjectOptimizer.preview(project))
                .getMessage().contains("Duplicate global start"));
        write("b.asm", "extern missing\ncall missing\n");
        assertTrue(assertThrows(IOException.class, () -> AsmProjectOptimizer.preview(project))
                .getMessage().contains("Unresolved external missing"));
        write("b.asm", "%include \"a.asm\"\n");
        assertThrows(IOException.class, () -> AsmProjectOptimizer.preview(project));
    }

    @Test @Tag("native")
    void previewSaveAndReopen() throws IOException {
        final var project = write("project.agm", """
                format win32
                include inc
                define ENABLE=1
                import system_proc
                module src/main.asm
                module helper.asm
                """);
        final var shared = write("inc/shared.inc", "%ifdef ENABLE\n%define VALUE 42\n%endif\n");
        final var main = write("src/main.asm", """
                %include "shared.inc"
                global entry
                extern helper
                entry:
                  mov eax, VALUE
                  call helper
                  ret
                """);
        final var helper = write("helper.asm", """
                %include "shared.inc"
                extern system_proc
                global helper
                helper:
                  mov eax, eax
                  mov eax, VALUE
                  call system_proc
                  ret
                """);
        final var before = Files.readAllBytes(helper);
        final var destination = root.resolve("out");
        final var preview = AsmProjectOptimizer.preview(project);
        assertEquals(Path.of("helper.asm"), preview.providers().get("helper"));
        assertEquals(Path.of("src/main.asm"), preview.modules().getFirst().path());
        assertFalse(Files.exists(destination));
        assertEquals(24, preview.before());
        // Shared definitions protect configuration-dependent edits.
        assertEquals(24, preview.after());
        final var saved = AsmProjectOptimizer.save(project, destination);
        assertEquals(preview.modules(), saved.modules());
        assertArrayEquals(before, Files.readAllBytes(helper));
        assertEquals(-1, Files.mismatch(shared, destination.resolve("inc/shared.inc")));
        assertEquals(-1, Files.mismatch(main, destination.resolve("src/main.asm")));
        assertTrue(Files.readString(destination.resolve("helper.asm")).contains("global helper"));
        final var log = new ByteArrayOutputStream();
        try (final var stream = new PrintStream(log)) {
            assertEquals(0, AsmCli.run(new String[]{"--project", destination.resolve("project.agm").toString(),
                    "--preview"}, stream, stream), log.toString());
        }
        assertTrue(log.toString().contains("Total: 24 -> 24"), log.toString());
        final var previous = Files.readAllBytes(destination.resolve("helper.asm"));
        assertThrows(FileAlreadyExistsException.class, () -> AsmProjectOptimizer.save(project, destination));
        assertArrayEquals(previous, Files.readAllBytes(destination.resolve("helper.asm")));
    }

    @Test @Tag("native")
    void exampleProject() throws IOException {
        final var example = Path.of("examples/project/demo.agm");
        final var preview = AsmProjectOptimizer.preview(example);
        assertEquals(14, preview.before());
        assertEquals(12, preview.after());
        assertTrue(preview.modules().getLast().diff().contains("--- helper.asm"));
        final var output = root.resolve("result");
        final var saved = AsmProjectOptimizer.save(example, output);
        assertEquals(preview.modules(), saved.modules());
        assertEquals(12, AsmProjectOptimizer.preview(output.resolve("demo.agm")).before());
        assertTrue(Files.readString(output.resolve("helper.asm")).contains("global helper"));
    }

    @Test @Tag("native")
    void lateVerificationFailure() throws IOException {
        final var project = write("project.agm", "strict\nimport helper\nmodule a.asm\nmodule b.asm");
        final var first = write("a.asm", "mov eax,eax\nret\n");
        final var second = write("b.asm", "extern helper\nglobal entry\nentry:\n  mov eax,eax\n  call helper\n  ret\n");
        final var original = Files.readString(second);
        final var out = root.resolve("out");
        assertTrue(assertThrows(IOException.class, () -> AsmProjectOptimizer.save(project, out))
                .getMessage().contains("INCONCLUSIVE"));
        assertFalse(Files.exists(out));
        assertEquals("mov eax,eax\nret\n", Files.readString(first));
        assertEquals(original, Files.readString(second));
        try (final var files = Files.list(root)) {
            assertEquals(3, files.count());
        }
    }
}

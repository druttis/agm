package org.dru.agm.asm.source;

import org.dru.agm.asm.source.AsmPreprocessorVisitor.Options;
import org.dru.agm.asm.source.AsmSourceOptimizer.Output;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_16LE;
import static org.dru.agm.asm.codegen.nasm.AsmNasmFormat.WIN32;
import static org.dru.agm.asm.source.AsmSourceOptimizer.Output.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmSourceOptimizerTest {
    private static final AsmTarget TARGET = new AsmTarget(AsmMode.BITS32, Set.of());
    private static final Options DEFAULT = new Options(Map.of(), List.of());

    private static AsmSourceFile source(final String text) {
        return AsmSourceFile.parse(Path.of("source.asm"), text);
    }

    private static AsmSourceOptimizer.Result optimize(final AsmSourceFile file, final Options options,
                                                       final Output output) {
        return AsmSourceOptimizer.optimize(file, options, TARGET, WIN32, output);
    }

    private static AsmSequence code(final AsmSourceFile file, final Options options) {
        final var expansion = AsmPreprocessorVisitor.preprocess(file, options);
        return AsmSequence.from(AsmNasmParser.parse(expansion, TARGET).program());
    }

    private static void equivalent(final AsmSequence before, final AsmSequence after) {
        for (int seed = 0; seed < 16; seed++) {
            final var state = AsmEmulator.State.random(seed);
            assertEquals(AsmEmulator.run(before, state), AsmEmulator.run(after, state));
        }
    }

    @Test
    void exactIntervalsAndEncoding(@TempDir final Path dir) throws Exception {
        final var path = dir.resolve("file.asm");
        final var text = "; header\r\nentry:\tMOV  eax,eax  ; keep\n\tadd eax,1\r\n\r\nret";
        Files.write(path, ("\ufeff" + text).getBytes(UTF_16LE));
        final var file = AsmSourceFile.read(path);
        final var result = optimize(file, DEFAULT, PRESERVE);
        assertEquals(1, result.edits().size());
        final var span = result.edits().getFirst().span();
        assertEquals("MOV  eax,eax", text.substring(span.start(), span.end()));
        assertEquals(2, span.line());
        assertArrayEquals(("\ufeff" + text.replace("MOV  eax,eax", "")).getBytes(UTF_16LE),
                result.file().orElseThrow().bytes());
        assertArrayEquals(file.bytes(), Files.readAllBytes(path));
        assertTrue(optimize(result.file().get(), DEFAULT, PRESERVE).edits().isEmpty());
    }

    @Test
    void replacementKeepsSpacingAndComments() {
        final var input = source("  mov\t eax ,  0 ; zero\n  add ebx,3 ; flags\n");
        final var result = optimize(input, DEFAULT, PRESERVE);
        assertEquals("  xor\t eax ,  eax ; zero\n  add ebx,3 ; flags\n", result.file().orElseThrow().text());
        equivalent(code(input, DEFAULT), code(result.file().get(), DEFAULT));
    }

    @Test
    void multipleCallsAndConfigurations() {
        final var input = source("""
                %macro copy 2
                    mov %1, %2 ; shared
                %endmacro
                copy ecx, ecx
                copy edx, ebx
                mov eax, 0 ; shared flags
                %ifdef CHANGE
                    add ebx, 7
                %else
                    mov esi, edi
                %endif
                """);
        final var change = new Options(Map.of("CHANGE", "1"), List.of());
        for (final var current : List.of(DEFAULT, change)) {
            final var preserved = optimize(input, current, PRESERVE);
            assertEquals(input.text(), preserved.file().orElseThrow().text());
            assertTrue(preserved.skipped().stream().anyMatch(s -> s.trace().stream().anyMatch(frame ->
                    frame.kind() == AsmExpansion.Kind.MACRO && frame.invocation().line() == 4)));
            for (final var config : List.of(DEFAULT, change))
                equivalent(code(input, config), code(preserved.file().get(), config));
            final var expanded = optimize(input, current, EXPANDED).file().orElseThrow();
            assertFalse(expanded.text().contains("%"));
            assertFalse(expanded.text().contains("mov ecx, ecx"));
            assertEquals(current == change, expanded.text().contains("xor eax, eax"));
            equivalent(code(input, current), code(expanded, DEFAULT));
        }
    }

    @Test
    void protectIncludeRepeatAndInactiveBranch(@TempDir final Path dir) throws Exception {
        final var path = dir.resolve("part.inc");
        final var original = "mov ebx, ebx ; include\nadd edi,1\n";
        Files.writeString(path, original);
        final var file = AsmSourceFile.parse(dir.resolve("main.asm"), """
                %include "part.inc"
                %if 0
                    unknown 1
                %endif
                %rep 2
                    mov ecx, ecx
                %endrep
                mov edx, edx ; shared
                add eax,1
                """);
        final var result = optimize(file, DEFAULT, PRESERVE);
        assertEquals(file.text(), result.file().orElseThrow().text());
        assertTrue(result.skipped().stream().anyMatch(s -> s.span().file().equals(path)));
        assertEquals(2, result.skipped().stream().filter(s -> s.span().line() == 6).count());
        final var expanded = optimize(file, DEFAULT, EXPANDED).file().orElseThrow();
        equivalent(code(file, DEFAULT), code(expanded, DEFAULT));
        assertEquals(original, Files.readString(path));
    }

    @Test
    void editOnlyActiveLiteralCopiesAcrossRegisterAlternatives() {
        final var file = source("""
                mov eax,eax ; common
                %ifdef ALT
                    mov ebx,ebx ; active
                    add ebx,1
                %else
                    mov ecx,ecx ; inactive
                    sub ecx,1
                %endif
                """);
        final var alt = new Options(Map.of("ALT", "1"), List.of());
        final var result = optimize(file, alt, PRESERVE);
        final var changed = result.file().orElseThrow();
        assertEquals(file.text().replace("mov eax,eax", "").replace("mov ebx,ebx", ""), changed.text());
        for (final var config : List.of(DEFAULT, alt))
            equivalent(code(file, config), code(changed, config));
    }

    @Test
    void alternateMnemonicAndLayoutAreProtected() {
        for (final var alternative : List.of("%define mov add", "dd start+1")) {
            final var input = source("%ifdef ALT\n" + alternative + "\n%endif\nstart: mov eax,eax\nret\n");
            final var preserved = optimize(input, DEFAULT, PRESERVE);
            assertSame(input, preserved.file().orElseThrow());
            assertTrue(preserved.skipped().stream().anyMatch(s -> s.span().line() == 4));
            final var alternate = new Options(Map.of("ALT", "1"), List.of());
            assertEquals(codeText(input, alternate), codeText(preserved.file().get(), alternate));
        }
    }

    private static String codeText(final AsmSourceFile file, final Options options) {
        return AsmPreprocessorVisitor.preprocess(file, options).text();
    }

    @Test
    void isolatedRemovalAndAmbiguousMapping() {
        final var only = source("  mov eax,eax ; keep");
        assertEquals("   ; keep", optimize(only, DEFAULT, PRESERVE).file().orElseThrow().text());
        final var input = source("%macro noop 0\n mov eax,eax\n%endmacro\nnoop\nmov ebx,ebx ; local\nadd eax,1\n");
        final var result = optimize(input, DEFAULT, PRESERVE);
        assertEquals(input.text().replace("mov ebx,ebx", ""), result.file().orElseThrow().text());
        equivalent(code(input, DEFAULT), code(result.file().get(), DEFAULT));
        final var continued = source("mov eax, " + (char) 92 + "\neax\nret\n");
        assertSame(continued, optimize(continued, DEFAULT, PRESERVE).file().orElseThrow());
    }

    @Test
    @Tag("native")
    void nasmOutputsForTwoConfigurations(@TempDir final Path dir) throws Exception {
        final var input = source("""
                bits 32
                section .text code
                %macro copy 2
                    mov %1, %2
                %endmacro
                copy ecx, ecx
                copy edx, ebx
                mov eax, 0
                %ifdef CHANGE
                    add ebx, 7
                %else
                    mov esi, edi
                %endif
                """);
        for (final var flag : List.of(false, true)) {
            final var config = flag ? new Options(Map.of("CHANGE", "1"), List.of()) : DEFAULT;
            final var definitions = flag ? "%define CHANGE 1\n" : "";
            final var preserved = optimize(input, config, PRESERVE).file().orElseThrow();
            final var expanded = optimize(input, config, EXPANDED).file().orElseThrow();
            final var expected = "bits 32\nsection .text code\nmov edx,ebx\n"
                    + (flag ? "xor eax,eax\nadd ebx,7\n" : "mov eax,0\nmov esi,edi\n");
            assertArrayEquals(AsmNasmParserTest.assemble(dir, WIN32, definitions + input.text()),
                    AsmNasmParserTest.assemble(dir, WIN32, definitions + preserved.text()));
            assertArrayEquals(AsmNasmParserTest.assemble(dir, WIN32, expected),
                    AsmNasmParserTest.assemble(dir, WIN32, expanded.text()));
        }
    }

    @Test
    void refuseUncertainPlans() {
        for (final var line : List.of("jmp eax", "call ebx", "jmp start+1", "mov eax,[start]", "mov eax,start", "dd start", "db 7",
                "mystery eax", "mov eax, $-start", "%unknown foo")) {
            final var input = source("start: mov eax,eax\n" + line + "\n");
            final var result = optimize(input, DEFAULT, PRESERVE);
            assertSame(input, result.file().orElseThrow(), line);
            assertTrue(result.edits().isEmpty());
            assertTrue(result.skipped().stream().anyMatch(s -> s.span().line() == 2 && !s.reason().isBlank()), line);
        }
        assertTrue(optimize(source("unknown eax"), DEFAULT, EXPANDED).file().isEmpty());
    }
}

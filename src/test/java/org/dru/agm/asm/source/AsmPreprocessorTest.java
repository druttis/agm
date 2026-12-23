package org.dru.agm.asm.source;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.source.AsmPreprocessorException.Kind.*;
import static org.dru.agm.asm.source.AsmPreprocessorVisitor.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmPreprocessorTest {
    private static final Path FILE = Path.of("main.asm");

    private static AsmExpansion expand(final String text) {
        return preprocess(AsmSourceFile.parse(FILE, text));
    }

    private static List<String> lines(final AsmExpansion expansion) {
        return expansion.lines().stream().map(AsmExpansion.Line::text).toList();
    }

    @Test
    void lazyDefinesImmediateAssignmentsAndActiveBranches() {
        final var source = AsmSourceFile.parse(FILE, """
                %define N 1
                %idefine Lazy N
                %assign saved LAZY + 4
                %define N 9
                %ifdef DEBUG
                    %if 0
                        %include "absent.inc"
                        %unsupported
                    %elif N = 9
                        db saved, lazy
                    %elif 1 / 0
                        %include "never.inc"
                    %endif
                %else
                    db 42
                %endif
                %undef lAzY
                %ifndef LAZY
                    db N, Lazy, 'N'
                %endif
                """);
        final var debug = new Options(Map.of("DEBUG", "1"), List.of());
        assertEquals(List.of("db 5 , 9", "db 9 , Lazy , 'N'"), lines(preprocess(source, debug)));
        assertEquals(List.of("db 42", "db 9 , Lazy , 'N'"), lines(preprocess(source)));
        assertEquals(preprocess(source, debug), preprocess(source, debug));
    }

    @Test
    void integerExpressionsAndParameterizedDefines() {
        final var result = expand("""
                %define sum(x,y) ((x)+(y))
                %assign N sum(0x10, 11b) * (3+1) << 1
                %assign S -5 // 2
                %assign U -2 / 2
                %assign R -5 %% 2
                %assign V (1+2*3 == 7 && (0ffh & 0b111) == 7) ? 10q : 0
                %assign C 'AB'
                %assign CMP 2 <=> 3
                %assign LARGE 0xffff_ffff_ffff_ffff + 1
                dq N,S,U,R,V,C,CMP,LARGE
                """);
        assertEquals(List.of("dq 152 , - 2 , 9223372036854775807 , - 1 , 8 , 16961 , - 1 , 0"), lines(result));
        assertEquals(SYNTAX, assertThrows(AsmPreprocessorException.class, () -> expand("%assign a 4 / 0")).kind());
    }

    @Test
    void includesUseOrderedPathsAndRetainOrigins(@TempDir final Path root) throws Exception {
        final var dir = Files.createDirectory(root.resolve("inc"));
        final var second = Files.createDirectory(root.resolve("second"));
        Files.writeString(second.resolve("lib.inc"), "%bad");
        final var lib = Files.writeString(dir.resolve("lib.inc"), """
                %define K 12
                %macro inner 1
                    mov %1, K
                %endmacro
                db K
                """);
        final var main = Files.writeString(root.resolve("main.asm"), """
                %define LIB "lib.inc"
                %include LIB
                %macro outer 1
                    inner %1
                %endmacro
                outer eax
                """);
        final var options = new Options(Map.of(), List.of(dir, second));
        final var result = preprocess(AsmSourceFile.read(main), options);
        assertEquals(List.of("db 12", "mov eax , 12"), lines(result));
        final var included = result.lines().getFirst();
        assertEquals(lib, included.origin().file());
        assertEquals(AsmExpansion.Kind.INCLUDE, included.trace().getFirst().kind());
        assertEquals(2, included.trace().getFirst().invocation().line());
        final var line = result.lines().getLast();
        assertEquals(lib, line.origin().file());
        assertEquals(3, line.origin().line());
        assertEquals("    mov %1, K\n", Files.readString(lib).substring(line.origin().start(), line.origin().end()));
        assertEquals(List.of(AsmExpansion.Kind.MACRO, AsmExpansion.Kind.MACRO, AsmExpansion.Kind.DEFINE),
                line.trace().stream().map(AsmExpansion.Frame::kind).toList());
        assertEquals(main, line.trace().getFirst().definition().file());
        assertEquals(6, line.trace().getFirst().invocation().line());
        assertEquals(lib, line.trace().get(1).definition().file());
        assertEquals(4, line.trace().get(1).invocation().line());
        assertEquals(6, line.tokens().get(1).origin().line());
        assertEquals(1, line.tokens().getLast().origin().line());
        assertThrows(UnsupportedOperationException.class, () -> line.trace().clear());
    }

    @Test
    void macroDefaultsLocalLabelsConcatenationAndRepeat() {
        final var output = expand("""
                %imacro Emit 1-2 7
                    %%loop: db %0, %1, %2
                    jmp %%loop
                    v%{1}: db "literal %1"
                %endmacro
                %assign i 2
                %rep 2
                    emit i
                    %assign i i + 1
                %endrep
                start: EMIT 4, {5,6}
                %define part item
                part %+ i: db i
                """);
        assertEquals(List.of("..@0.loop : db 2 , 2 , 7", "jmp ..@0.loop", "v2 : db \"literal %1\"",
                "..@1.loop : db 2 , 3 , 7", "jmp ..@1.loop", "v3 : db \"literal %1\"",
                "start :", "..@2.loop : db 2 , 4 , 5 , 6", "jmp ..@2.loop", "v4 : db \"literal %1\"",
                "item4 : db 4"), lines(output));
        assertEquals(AsmExpansion.Kind.REPEAT, output.lines().getFirst().trace().getFirst().kind());
        assertEquals(List.of("db 4", "db 5", "db 6", "db 7"), lines(expand("""
                %assign n 4
                %rep 2
                    %rep 2
                        db n
                        %assign n n+1
                    %endrep
                %endrep
                """)));
    }

    @Test
    void inactiveIncludesAreNeverOpenedAndMissingActiveFilesAreLocated(@TempDir final Path root) {
        final var source = AsmSourceFile.parse(root.resolve("main.asm"), """
                %if 0
                    %include "missing.inc"
                %else
                    %include "active.inc"
                %endif
                """);
        final var failure = assertThrows(AsmPreprocessorException.class, () -> preprocess(source));
        assertEquals(INCLUDE, failure.kind());
        assertEquals(4, failure.span().line());
        assertTrue(failure.getMessage().contains("active.inc"));
        assertTrue(failure.getMessage().contains("main.asm:4"));
    }

    @Test
    void recursiveMacrosIncludesAndOversizedExpansionsFailWithLocations(@TempDir final Path root) throws Exception {
        final var options = new Options(Map.of(), List.of(), StandardCharsets.UTF_8, 5, 120);
        final var path = Files.writeString(root.resolve("loop.asm"), "%include \"loop.asm\"");
        final var recursive = assertThrows(AsmPreprocessorException.class, () -> preprocess(AsmSourceFile.read(path), options));
        assertEquals(LIMIT, recursive.kind());
        assertEquals(5, recursive.trace().size());
        for (final var text : List.of("%macro f 0\nf\n%endmacro\nf", "%define A B\n%define B A\ndb A",
                "%rep 10000000\n%endrep", "%rep 80\ndb 1\n%endrep", "%assign x ((((((1))))))")) {
            final var failure = assertThrows(AsmPreprocessorException.class,
                    () -> preprocess(AsmSourceFile.parse(FILE, text), options));
            assertEquals(LIMIT, failure.kind(), failure::getMessage);
            assertEquals(FILE, failure.span().file());
        }
    }

    @Test
    void guardedRecursiveIncludeUsesCurrentDefinitions(@TempDir final Path root) throws Exception {
        final var main = Files.writeString(root.resolve("main.asm"), """
                %ifndef INCLUDED
                    %define INCLUDED
                    %include "main.asm"
                    db 2
                %else
                    db 1
                %endif
                """);
        final var output = preprocess(AsmSourceFile.read(main));
        assertEquals(List.of("db 1", "db 2"), lines(output));
        assertEquals(AsmExpansion.Kind.INCLUDE, output.lines().getFirst().trace().getFirst().kind());
        assertTrue(output.lines().getLast().trace().isEmpty());
    }

    @Test
    void unsupportedConstructsDoNotSilentlyDisappear() {
        for (final var text : List.of("%rotate 1", "%ifctx a,b\ndb 1\n%endif", "%macro m 1+\n%endmacro",
                "%include `a\\b.inc`", "%assign n symbol + 1", "%unclosed", "db __?BITS?__", "db %[a]")) {
            final var failure = assertThrows(AsmPreprocessorException.class, () -> expand(text));
            assertEquals(UNSUPPORTED, failure.kind(), failure::getMessage);
            assertEquals(1, failure.span().line());
        }
        final var nested = assertThrows(AsmPreprocessorException.class,
                () -> expand("%macro f 0\n%rotate 1\n%endmacro\nf"));
        assertEquals(2, nested.span().line());
        assertEquals(4, nested.trace().getFirst().invocation().line());
    }
}

package org.dru.agm.asm.source;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class AsmPreprocessorNativeTest {
    @TempDir Path root;

    private void compare(final Path main, final AsmPreprocessorVisitor.Options options) throws Exception {
        final var command = new ArrayList<>(List.of(System.getenv().getOrDefault("NASM_EXE", "nasm"), "-E"));
        options.definitions().forEach((key, value) -> command.add("-D" + key + "=" + value));
        options.includePaths().forEach(path -> command.add("-I" + path + "/"));
        command.add(main.getFileName().toString());
        final var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        final var log = process.inputReader().readAllLines();
        assertEquals(0, process.waitFor(), log::toString);
        final var reference = log.stream().filter(line -> !line.startsWith("%line ")).map(line ->
                AsmSourceFile.parse(main, line).tokens().stream().filter(t -> !t.trivia())
                        .map(AsmSourceToken::value).toList()).filter(row -> !row.isEmpty()).toList();
        final var output = AsmPreprocessorVisitor.preprocess(AsmSourceFile.read(main), options);
        final var actual = output.lines().stream().map(row ->
                row.tokens().stream().map(AsmExpansion.Token::value).toList()).toList();
        assertEquals(reference, actual, output::text);
    }

    @Test
    void sameFilesWithDifferentDefinitionsAndSearchOrder() throws Exception {
        final var first = Files.createDirectory(root.resolve("one"));
        final var second = Files.createDirectory(root.resolve("two"));
        Files.writeString(first.resolve("values.inc"), "%define BASE 3\n");
        Files.writeString(second.resolve("values.inc"), "%define BASE 0xf\n");
        Files.writeString(root.resolve("macros.inc"), """
                %include "values.inc"
                %define add(a,b) ((a)+(b))
                %idefine count 2
                %macro emit 1-2 7
                    %%again: mov eax, %1
                    db %0, %2
                    jmp %%again
                %endmacro
                """);
        final var main = Files.writeString(root.resolve("main.asm"), """
                %include "macros.inc"
                %ifdef DEBUG
                    %assign n add(BASE,DELTA)
                    %rep COUNT
                        emit n
                        %assign n n+1
                    %endrep
                %elif DELTA == 4
                    start: emit BASE, {1,2}
                %else
                    %ifndef MISSING
                        db "literal ; DELTA", BASE
                    %else
                        %include "inactive.inc"
                    %endif
                %endif
                %undef BASE
                %ifndef BASE
                    db DELTA
                %endif
                """);
        for (final var dirs : List.of(List.of(first, second), List.of(second, first)))
            for (final var defs : List.of(Map.of("DEBUG", "1", "DELTA", "2"), Map.of("DELTA", "4"),
                    Map.of("DELTA", "8")))
                compare(main, new AsmPreprocessorVisitor.Options(defs, dirs));
    }

    @Test
    void operatorsAndMacroLocalLabels() throws Exception {
        final var main = Files.writeString(root.resolve("operators.asm"), """
                %assign i 0xff & 0b111
                %assign a (i * 3 + 1) << 1
                %assign b -5 // 2
                %assign c -5 %% 2
                %assign d 12q + 0ffh
                %assign e (-4 >>> 1) + 10
                %assign f 1 ? 2 : 3
                %assign g 9 <=> 8
                %if (a > 20) && (b < 0)
                    db i,a,b,c,d,e,f,g
                %endif
                %imacro labelFor 1
                    %%start: db %1
                    name%{1}: jmp %%start
                %endmacro
                LABELFOR 2
                labelFor 3
                """);
        compare(main, new AsmPreprocessorVisitor.Options(Map.of(), List.of()));
    }
}

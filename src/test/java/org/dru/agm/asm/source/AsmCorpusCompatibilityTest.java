package org.dru.agm.asm.source;

import org.dru.agm.asm.analysis.AsmControlFlow;
import org.dru.agm.asm.analysis.AsmReachingDefinitions;
import org.dru.agm.asm.analysis.AsmSimdAccess;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmCorpusCompatibilityTest {
    @Test
    void vexRegisterEffects() {
        final var target = new AsmTarget(AsmMode.BITS64, EnumSet.allOf(AsmFeature.class));
        final var program = AsmNasmParser.parse(expand("vpor ymm0,ymm1\nvmovdqu xmm0,xmm1\nvzeroupper\ncpuid"), target).program();
        final var nodes = program.sections().getFirst().children().stream().map(AsmInstructionNode.class::cast).toList();
        assertEquals(List.of(YMM0, YMM0, YMM1), nodes.getFirst().operands());
        assertEquals(-1, AsmSimdAccess.analyze(nodes.getFirst(), target).reads().get(YMM0));
        assertEquals(-1, AsmSimdAccess.analyze(nodes.get(1), target).writes().get(YMM0));
        assertEquals(0xffff0000, AsmSimdAccess.analyze(nodes.get(2), target).writes().get(YMM0));
        assertTrue(AsmEffects.analyze(nodes.getLast(), target).writes().containsAll(Set.of(EAX, EBX, ECX, EDX)));
        AsmReachingDefinitions.analyze(AsmControlFlow.build(program));
        assertThrows(IllegalArgumentException.class, () -> parse("vpor ymm0,ymm1", AsmMode.BITS64));
    }

    @Test @Tag("native")
    void layoutAndEncodingHints(@TempDir final Path dir) throws Exception {
        final var text = """
                section .text
                anchor: nop
                times (($$-$)&7) db 0x90
                times 2 nop
                lea rdi,[dword rdi-2]
                mov eax,[rsi+1024+(rcx-16)]
                mov eax,[rsi+(rcx-16)*1]
                mov eax,[r9+1024+(rbx-16)]
                vpor ymm0,ymm1
                vpsrldq xmm0,8
                call near done
                jnl done
                done: ret
                """;
        final var target = new AsmTarget(AsmMode.BITS64, EnumSet.allOf(AsmFeature.class));
        final var program = AsmNasmParser.parse(expand(text), target).program();
        assertSame(program, program.accept(new AsmRewriterVisitor<Void>(), null));
        roundTrip(dir, text, program, AsmNasmFormat.WIN64);
        final var bin = "bits 16\nmov al,[byte si-128]\nmov al,[byte si+127]\n";
        roundTrip(dir, bin, parse(bin, AsmMode.BITS16), AsmNasmFormat.BIN);
        assertThrows(IllegalArgumentException.class, () -> parse("mov al,[byte si+128]", AsmMode.BITS16));
    }

    private static final String MACROS = """
            %define ARG Test
            %imacro emit 1-2.nolist 7
            %ifnidn %1, test
              %ifidni %1, test
                db %2
              %endif
            %endif
            %endmacro
            EMIT ARG
            emit Test, 3
            %ifidn ,
              db 0
            %elifidn 'a',"a"
              db 4
            %endif
            """;

    private static AsmExpansion expand(final String text) {
        return AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("module.asm"), text));
    }

    private static AsmProgramNode parse(final String text, final AsmMode mode) {
        return AsmNasmParser.parse(expand(text), new AsmTarget(mode, Set.of(AsmFeature.X87))).program();
    }

    @Test
    void macrosAndLimits() {
        assertEquals("db 7\ndb 3\ndb 4\n", expand(MACROS).text());
        assertThrows(AsmPreprocessorException.class, () -> expand("%imacro m 1.bad\n%endmacro"));
        assertThrows(AsmPreprocessorException.class, () -> expand("%imacro m 1.nolist\n%endmacro\nm a,b"));
        for (final var count : List.of("-1", "1000001"))
            assertThrows(IllegalArgumentException.class, () -> parse("times " + count + " db 1", AsmMode.BITS16));
        for (final var count : List.of("$ +", "$ $", "($$-$", "$$ * / $"))
            assertThrows(IllegalArgumentException.class, () -> parse("times " + count + " db 1", AsmMode.BITS32));
    }

    @Test
    void effectsAndVerification() {
        final var p = parse("cmpsb\nstosb\nxlatb\nfinit\nfisub word [rax]", AsmMode.BITS64);
        final var effects = p.sections().getFirst().children().stream()
                .map(n -> AsmEffects.analyze((AsmInstructionNode) n, p.target())).toList();
        assertTrue(effects.get(0).readsMemory());
        assertEquals(Set.of(RSI, RDI), effects.get(0).writes());
        assertEquals(Set.of(AsmEffects.Flag.DF), effects.get(0).flagsRead());
        assertTrue(effects.get(1).writesMemory());
        assertEquals(Set.of(AL, RDI), effects.get(1).reads());
        assertEquals(Set.of(RBX, AL), effects.get(2).reads());
        assertEquals(AsmEffects.FpuState.X87_RESET, effects.get(3).fpuState());
        assertTrue(effects.get(4).readsMemory() && effects.get(4).writes().contains(ST0));
        assertEquals("INCONCLUSIVE", AsmVerification.check(p, p, new AsmFlow.Limits(64, 8)).verdict().name());
        for (final var invalid : List.of("cmpsb al", "stosb al", "xlatb ax", "finit ax", "fisub qword [rax]"))
            assertThrows(IllegalArgumentException.class, () -> parse(invalid, AsmMode.BITS64));
    }

    @Test @Tag("native")
    void nasm(@TempDir final Path dir) throws Exception {
        Files.writeString(dir.resolve("macros.asm"), MACROS);
        final var process = new ProcessBuilder(System.getenv().getOrDefault("NASM_EXE", "nasm"), "-E", "macros.asm")
                .directory(dir.toFile()).start();
        assertEquals(expand(MACROS).text().lines().toList(), process.inputReader().lines()
                .map(String::strip).filter(l -> l.startsWith("db ")).toList());
        assertEquals(0, process.waitFor());
        final var bin = "bits 16\norg 100h\nsection .text\nmov ax,$1234\nhere equ $-1\nbase equ $$+2\nalign 8\ndw here,base\n";
        final var program = parse(bin, AsmMode.BITS16);
        assertTrue(AsmControlFlow.build(program).layoutSensitive());
        assertSame(program, AsmOptimizer.optimize(program));
        roundTrip(dir, bin.replace("$1234", "0x1234"), program, AsmNasmFormat.BIN);
        final var win = """
                bits 64
                section .text
                default rel
                mov eax,[item]
                mov edx,[abs item]
                default abs
                mov ecx,[abs item]
                ret
                section .data
                item: times 2 dq -1.5, 0.125
                times 0 db 1
                tail: times 2 dq item+8
                """;
        final var parsed = parse(win, AsmMode.BITS64);
        roundTrip(dir, win, parsed, AsmNasmFormat.WIN64);
        final var implicit = win.replace("ecx,[abs item]", "ecx,[item]");
        assertEquals(AsmNasmWriterVisitor.generate(parsed, AsmNasmFormat.WIN64),
                AsmNasmWriterVisitor.generate(parse(implicit, AsmMode.BITS64), AsmNasmFormat.WIN64));
        final var optimizer = new AsmFileOptimizer(parsed.target(), AsmNasmFormat.WIN64,
                new AsmPreprocessorVisitor.Options(Map.of(), List.of()), AsmSourceOptimizer.Output.PRESERVE,
                AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE, null, true);
        final var input = Files.writeString(dir.resolve("input.asm"), implicit);
        assertTrue(optimizer.preview(input, null).diff().isEmpty());
        assertEquals(implicit, Files.readString(input));
    }

    private static void roundTrip(final Path dir, final String text, final AsmProgramNode program,
                                  final AsmNasmFormat format) throws Exception {
        final var generated = AsmNasmWriterVisitor.generate(program, format);
        assertArrayEquals(AsmNasmParserTest.assemble(dir, format, text),
                AsmNasmParserTest.assemble(dir, format, generated), generated);
    }
}

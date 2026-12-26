package org.dru.agm.asm.source;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.AsmDifference;
import org.dru.agm.asm.operand.AsmMemory;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.x86.AsmMode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmEncodingTest {
    private static final String DEMO = """
            section .data
            patches_data: db 4, 5, 6
            patches_end:
            section .bss
            normalized: resd patches_end - patches_data
            syn_bss_end:
            section .text
                mov ecx, syn_bss_end - normalized
                ret
            """;

    @Test
    void differencesRemainSymbolic() {
        final var program = parse(DEMO, BITS32);
        final var graph = AsmControlFlow.build(program);
        assertTrue(graph.layoutSensitive());
        assertSame(program, AsmOptimizer.optimize(program));
        assertInstanceOf(AsmDifference.class, graph.sites().getFirst().node().operands().getLast());
        assertEquals(List.of("patches_end", "patches_data", "syn_bss_end", "normalized"),
                AsmSymbolAnalysisVisitor.analyze(program).references().stream().map(r -> r.symbol().name()).toList());
        for (final var invalid : List.of("resd patches_end - normalized", "resd patches_end", "resd unknown - patches_data"))
            assertThrows(IllegalArgumentException.class,
                    () -> parse(DEMO.replace("resd patches_end - patches_data", invalid), BITS32));
        assertThrows(IllegalArgumentException.class, () -> parse(DEMO.replace(" - normalized", " - patches_data"), BITS32));
        final var explicit = parse(DEMO.replace("ecx, ", "ecx, dword ").replace(" - normalized", " - normalized + 4"), BITS32);
        final var mov = AsmControlFlow.build(explicit).sites().getFirst().node();
        assertEquals(4, ((AsmDifference) mov.operands().getLast()).addend());
    }

    @Test
    @Tag("native")
    void demoLayout(@TempDir final Path dir) throws Exception {
        final var format = AsmNasmFormat.WIN32;
        final var generated = AsmNasmWriterVisitor.generate(parse(DEMO, BITS32), format);
        assertArrayEquals(AsmNasmParserTest.assemble(dir, format, DEMO),
                AsmNasmParserTest.assemble(dir, format, generated));
        final var path = Files.writeString(dir.resolve("demo.asm"), DEMO);
        assertEquals(0, AsmCli.run(new String[]{path.toString(), "--format", "win32", "--features",
                "x87", "--goal", "size", "--relocatable-code", "--output-mode", "expanded", "--preview"},
                System.out, System.err));
    }

    @Test
    void x87StateAndFeatures() {
        final var split = AsmControlFlow.build(parse("fninit\nfld1\nfxtract", BITS32, AsmFeature.X87));
        final var pair = AsmX87Stack.analyze(split, 0).after().get(2).slots();
        assertEquals(2, pair.size());
        assertNotEquals(pair.getFirst(), pair.getLast());
        for (final var mode : AsmMode.values()) {
            final var graph = AsmControlFlow.build(parse("""
                    fninit
                    fld1
                    fldlg2
                    fucompp
                    fldl2t
                    fsincos
                    fnstenv [bx]
                    fsave [bx]
                    """.replace("[bx]", mode == BITS64 ? "[rbx]" : "[bx]"), mode, AsmFeature.X87));
            final var stack = AsmX87Stack.analyze(graph, 0);
            assertEquals(-2, graph.sites().get(3).effects().x87Delta());
            assertEquals(new AsmX87Stack.State(AsmX87Stack.Status.KNOWN, List.of()), stack.after().get(3));
            assertEquals(AsmX87Stack.Status.UNKNOWN, stack.after().get(5).status());
            assertEquals(mode == BITS16 ? 14 : 28,
                    ((AsmMemory) graph.sites().get(6).node().operands().getFirst()).size().bytes());
            assertEquals(mode == BITS16 ? 94 : 108,
                    ((AsmMemory) graph.sites().get(7).node().operands().getFirst()).size().bytes());
            assertEquals(stack.after().get(3), stack.after().get(7));
        }
        assertThrows(IllegalArgumentException.class, () -> parse("fisttp dword [eax]", BITS32, AsmFeature.X87));
        assertThrows(IllegalArgumentException.class, () -> parse("fcmove st1", BITS32, AsmFeature.X87));
        final var sites = AsmControlFlow.build(parse("fcmovbe st1\nfcmovnu st2\nfisttp qword [eax]",
                BITS32, AsmFeature.X87, AsmFeature.CMOV, AsmFeature.SSE3)).sites();
        assertEquals(Set.of(AsmEffects.Flag.CF, AsmEffects.Flag.ZF), sites.getFirst().effects().flagsRead());
        assertEquals(Set.of(AsmEffects.Flag.PF), sites.get(1).effects().flagsRead());
        assertTrue(sites.getLast().effects().writesMemory());
        assertEquals(-1, sites.getLast().effects().x87Delta());
    }

    @Test
    @Tag("native")
    void x87Shorthand(@TempDir final Path dir) throws Exception {
        final var source = """
                bits 32
                fadd
                fsub
                fsubr
                fmul
                fdiv
                fdivr
                faddp
                fsub to st3
                fdiv st0
                fld
                fst
                fstp
                ffree
                ffreep
                fcom
                fucomp st0, st1
                fxch st1, st0
                fxch st0, st3
                fcomip
                fcmove
                fcmovnu st3
                fbld [ebx]
                fbstp [ebx]
                wait
                fwait
                """;
        final var p = parse(source, BITS32, AsmFeature.X87, AsmFeature.CMOV);
        final var generated = AsmNasmWriterVisitor.generate(p, AsmNasmFormat.BIN);
        assertArrayEquals(AsmNasmParserTest.assemble(dir, AsmNasmFormat.BIN, source),
                AsmNasmParserTest.assemble(dir, AsmNasmFormat.BIN, generated), generated);
    }

    private static AsmProgramNode parse(final String text, final AsmMode mode, final AsmFeature... features) {
        final var file = AsmSourceFile.parse(Path.of("module.asm"), text);
        return AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), new AsmTarget(mode, Set.of(features))).program();
    }

    @Test
    void rejectedForms() {
        for (final var text : List.of("sub esp, byte -129", "and rsp, byte 128", "mov eax, byte 4",
                "jmp near rax", "rep", "rep\nret", "pop cs", "pushfd", "fstsw bx", "fcom word [rax]"))
            assertThrows(IllegalArgumentException.class, () -> parse(text, BITS64, AsmFeature.X87), text);
        assertThrows(IllegalArgumentException.class, () -> parse("pop cs", BITS16));
        assertThrows(IllegalArgumentException.class, () -> parse("pinsrq xmm0, rax, 1", BITS64, AsmFeature.SSE2));
        assertThrows(IllegalArgumentException.class, () -> parse("vmovdqu ymm0, ymm1", BITS64, AsmFeature.SSE41));
        assertThrows(IllegalArgumentException.class, () ->
                parse("vinserti128 ymm0, ymm0, xmm0, 0", BITS64, AsmFeature.AVX));
        assertThrows(IllegalArgumentException.class, () ->
                parse("pcmpeqw ymm0, ymm1", BITS64, AsmFeature.AVX2));
        assertThrows(IllegalArgumentException.class, () ->
                parse("section .text align=16\nsection .text align=32", BITS32));
    }

    @Test
    void ftstReadsTopWithoutPoppingOrWritingIntegerFlags() {
        for (final var mode : AsmMode.values()) {
            assertThrows(IllegalArgumentException.class, () -> parse("ftst", mode));
            assertThrows(IllegalArgumentException.class, () -> parse("ftst st0", mode, AsmFeature.X87));
            final var graph = AsmControlFlow.build(parse("ftst", mode, AsmFeature.X87));
            final var effects = graph.sites().getFirst().effects();
            assertEquals(Set.of(ST0), effects.reads());
            assertTrue(effects.writes().isEmpty());
            assertTrue(effects.flagsWritten().isEmpty() && effects.flagsUndefined().isEmpty());
            assertEquals(AsmEffects.FpuState.X87, effects.fpuState());
            assertTrue(effects.mayTrap());
            assertTrue(graph.layoutSensitive());
            final var loaded = AsmControlFlow.build(parse("fninit\nfld1\nftst", mode, AsmFeature.X87));
            final var stack = AsmX87Stack.analyze(loaded, 0);
            assertEquals(AsmX87Stack.Status.KNOWN, stack.before().get(2).status());
            assertEquals(stack.before().get(2), stack.after().get(2));
            final var empty = AsmControlFlow.build(parse("fninit\nftst", mode, AsmFeature.X87));
            assertEquals(AsmX87Stack.Status.UNDERFLOW, AsmX87Stack.analyze(empty, 0).after().get(1).status());
        }
    }

    @Tag("native")
    @Test
    void ftstStatusWordRoundTrip(@TempDir final Path dir) throws Exception {
        final var source = "section .text\nfld1\nftst\nfstsw ax\nsahf\nret\n";
        final var program = parse(source, BITS32, AsmFeature.X87);
        final var format = AsmNasmFormat.WIN32;
        final var generated = AsmNasmWriterVisitor.generate(AsmOptimizer.optimize(program), format);
        assertArrayEquals(AsmNasmParserTest.assemble(dir, format, source),
                AsmNasmParserTest.assemble(dir, format, generated));
    }

    @Test
    void effectsAndStack() {
        final var graph = AsmControlFlow.build(parse("""
                pushf
                popf
                rep
                movsb
                fstenv [rax]
                fstcw [rax]
                fldcw [rax]
                fcom qword [rax]
                fstsw ax
                fdiv
                jmp $$
                """, BITS64, AsmFeature.X87));
        final var sites = graph.sites();
        final var stack = AsmStackAnalysis.analyze(AsmControlFlow.build(parse("pushf\npopf", BITS64)));
        assertEquals(8, stack.implicitSlots().get(0).bytes());
        assertEquals(stack.implicitSlots().get(0), stack.implicitSlots().get(1));
        assertEquals(EnumSet.allOf(AsmEffects.Flag.class), sites.getFirst().effects().flagsRead());
        assertEquals(EnumSet.allOf(AsmEffects.Flag.class), sites.get(1).effects().flagsWritten());
        final var repeat = sites.get(2).effects();
        assertTrue(repeat.readsMemory() && repeat.writesMemory());
        assertEquals(Set.of(RCX, RDI, RSI), repeat.writes());
        assertTrue(repeat.flagsRead().contains(AsmEffects.Flag.DF));
        assertTrue(sites.get(3).effects().writesMemory());
        assertTrue(sites.get(4).effects().writesMemory());
        assertTrue(sites.get(5).effects().readsMemory());
        assertTrue(sites.get(6).effects().reads().contains(ST0));
        assertTrue(sites.get(6).effects().flagsWritten().isEmpty());
        assertTrue(sites.get(7).effects().writes().contains(AX));
        assertEquals(-1, sites.get(8).effects().x87Delta());
        assertEquals(AsmEffects.Flow.JUMP, sites.getLast().effects().flow());
        assertTrue(graph.layoutSensitive());
        assertTrue(XMM0.overlaps(YMM0));
        assertFalse(XMM0.writeCovers(YMM0, BITS64));
        assertTrue(YMM0.writeCovers(XMM0, BITS64));
    }

    @Test
    void selfModifyingCode() {
        final var p = parse("""
                org 100h
                start: mov ax, ax
                patch equ $-1
                mov al, [byte si+patch]
                mov [si+patch-start], al
                db patch
                """, BITS16);
        assertTrue(AsmControlFlow.build(p).layoutSensitive());
        assertSame(p, AsmOptimizer.optimize(p));
        final var references = AsmSymbolAnalysisVisitor.analyze(p).references();
        assertTrue(references.stream().anyMatch(r -> r.symbol().name().equals("start")));
    }

    @Tag("native")
    @Test
    void forcedWidthsAndDistances(@TempDir final Path dir) throws Exception {
        for (final int gap : List.of(1, 127, 128, 256)) {
            final var source = "bits 32\nsub esp, byte -128\nand esp, byte 127\njz near done\ntimes "
                    + gap + " db 90h\ndone: ret\n";
            final var p = parse(source, BITS32);
            final var generated = AsmNasmWriterVisitor.generate(AsmOptimizer.optimize(p), AsmNasmFormat.BIN);
            assertTrue(generated.contains("jz near"));
            assertTrue(generated.contains("byte -128"));
            final var bytes = AsmNasmParserTest.assemble(dir, AsmNasmFormat.BIN, generated);
            assertArrayEquals(AsmNasmParserTest.assemble(dir, AsmNasmFormat.BIN, source), bytes);
            assertEquals(gap, java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(8));
        }
    }
}

package org.dru.agm.asm.source;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.*;

import static org.dru.agm.asm.x86.AsmMode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmEncodingTest {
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

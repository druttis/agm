package org.dru.agm.asm.source;

import org.dru.agm.asm.analysis.AsmSymbolAnalysisVisitor;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.source.AsmNasmParser.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.x86.AsmMode.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmNasmParserTest {
    private static final AsmTarget TARGET = new AsmTarget(BITS64, Set.of());

    private static AsmExpansion expand(final String text) {
        return AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("module.asm"), text));
    }

    @Test
    void bssAlignmentCannotSpecifyInitializedPadding() {
        assertThrows(ParseException.class, () -> AsmNasmParser.parse(
                expand("section .bss\nresb 1\nalign 4, db 0\n"), TARGET));
        assertThrows(ParseException.class, () -> AsmNasmParser.parse(
                expand("section .data\nalignb 4\n"), TARGET));
    }

    @Test
    void scopesAndExplicitFunctions() {
        final var expansion = expand("""
                [bits 64]
                global one, two
                one: jmp .done
                .done: ret
                two: jmp .done
                .done: ret
                """);
        final var flat = AsmNasmParser.parse(expansion, TARGET);
        assertThrows(IllegalStateException.class, flat::requireFunctions);
        final var result = AsmNasmParser.parse(expansion, TARGET,
                List.of(new FunctionRange("one", "two"), new FunctionRange("two", null)));
        final var program = result.requireFunctions();
        assertEquals(2, program.sections().getFirst().children().size());
        assertEquals(List.of("one.done", "two.done"), AsmSymbolAnalysisVisitor.analyze(program)
                .references().stream().map(r -> r.symbol().name()).toList());
        assertThrows(ParseException.class, () -> AsmNasmParser.parse(expansion, TARGET,
                List.of(new FunctionRange("one", null), new FunctionRange("two", null))));
    }

    @Test
    void addressesAndRelocations() {
        final var result = AsmNasmParser.parse(expand("""
                section .text
                mov eax, [rbx+4*rcx+table-(1<<3)]
                section .data
                table dq entry+8, 0
                section .text
                entry: lea rax, [rel table]
                """), TARGET);
        final var program = result.program();
        final var code = program.sections().getFirst().children();
        assertEquals(3, code.size());
        final var mov = (AsmInstructionNode) code.getFirst();
        assertEquals(2, result.origins().get(mov).origin().line());
        assertEquals(new AsmMemory(AsmOperandSize.DWORD, null, AsmRegister.RBX, AsmRegister.RCX, 4,
                -8, program.symbols().symbols().get("table")), mov.operands().getLast());
        final var refs = AsmSymbolAnalysisVisitor.analyze(program).references();
        assertEquals("entry", refs.getLast().symbol().name());
        assertEquals(8, refs.getLast().addend());
    }

    @Test
    void macroOriginsAndDefaultAddressing() {
        final var parsed = AsmNasmParser.parse(expand("""
                default rel
                %macro readValue 0
                    %%local: mov eax, [value]
                    jnz %%local
                %endmacro
                readValue
                readValue
                mov ecx, [abs value]
                section .data
                value dd 42
                """), TARGET);
        final var code = parsed.program().sections().getFirst().children();
        for (int i = 0; i < 2; i++) {
            final var mov = (AsmInstructionNode) code.get(i * 3 + 1);
            assertEquals(6 + i, parsed.origins().get(mov).trace().getFirst().invocation().line());
            assertEquals(AsmRegister.RIP, ((AsmMemory) mov.operands().getLast()).base());
        }
        final var absolute = (AsmInstructionNode) code.getLast();
        assertNull(((AsmMemory) absolute.operands().getLast()).base());
        final var text = AsmNasmWriterVisitor.generate(parsed.program(), AsmNasmFormat.WIN64);
        assertTrue(text.contains("..@0.local:"));
        assertTrue(text.contains("..@1.local:"));
    }

    @Test
    void diagnostics() {
        for (final var invalid : List.of("bits 32", "mov eax,[rax*3]", "inc [rax]", "fld1",
                "movaps xmm0,xmm1", "addpd xmm0,xmm1", "jmp missing", "dd missing", "section .bss\ndb 1",
                "global missing", "x: nop\nx: nop", "mov eax,[rel rax]", "mov eax, [rax+rbx+rcx]"))
            assertThrows(ParseException.class, () -> AsmNasmParser.parse(expand(invalid), TARGET), invalid);
        final var error = assertThrows(ParseException.class, () -> AsmNasmParser.parse(expand("""
                %macro bad 1
                 mov eax, %1
                %endmacro
                bad unknown
                """), TARGET));
        assertTrue(error.getMessage().contains("module.asm:2"));
        assertEquals(4, error.line().trace().getFirst().invocation().line());
    }

    @Test
    @Tag("native")
    void binary(@TempDir final Path dir) throws Exception {
        compare(dir, BITS16, AsmNasmFormat.BIN, """
                bits 16
                section .text
                start: mov ax, [bx+si+4]
                a32 mov ax, [esi+ecx*2]
                jmp .end
                dw start+2
                .end: ret
                section .data
                db 'abc', (2+3)*4, 0ffh
                align 8, db 85
                dw 'abc', -1
                """);
    }

    @Test
    @Tag("native")
    void coff(@TempDir final Path dir) throws Exception {
        for (final var mode : List.of(BITS32, BITS64)) {
            final boolean wide = mode == BITS64;
            compare(dir, mode, wide ? AsmNasmFormat.WIN64 : AsmNasmFormat.WIN32, """
                    bits %d
                    global entry
                    extern helper
                    section .text code
                    entry:
                        mov eax, [%sitems+4]
                        fld dword [eax]
                        fstp dword [eax]
                        movups xmm0, [eax]
                        cvtsi2ss xmm1, eax
                        addpd xmm0, xmm1
                        jnz .done
                        call helper
                    .done: ret
                    section .data data
                    items: dd 1, 2
                    align 16, db 0
                    %s helper+4, entry
                    section .bss bss
                    buffer resd 12
                    align 8
                    aligned resd 1
                    alignb 16
                    """.formatted(wide ? 64 : 32, wide ? "rel " : "", wide ? "dq" : "dd"));
        }
    }

    @Test
    void stateImageEffectsAndInvalidInputs() {
        final var target = new AsmTarget(BITS32, Set.of(AsmFeature.X87));
        final var source = expand("fnsave [esp]\nfrstor [esp]\n");
        final var code = AsmNasmParser.parse(source, target).program().sections().getFirst().children();
        final var save = (AsmInstructionNode) code.getFirst();
        final var restore = (AsmInstructionNode) code.getLast();
        final var a = AsmEffects.analyze(save, target);
        final var b = AsmEffects.analyze(restore, target);
        assertEquals(108, ((AsmMemory) save.operands().getFirst()).size().bytes());
        assertTrue(a.writesMemory() && !a.readsMemory() && a.reads().contains(AsmRegister.ST7));
        assertTrue(b.readsMemory() && !b.writesMemory() && b.writes().contains(AsmRegister.ST7));
        assertEquals(AsmEffects.FpuState.X87_RESET, a.fpuState());
        assertEquals(AsmEffects.FpuState.X87_RESTORE, b.fpuState());
        assertThrows(ParseException.class, () -> AsmNasmParser.parse(source, new AsmTarget(BITS32, Set.of())));
        for (final var input : List.of("frstor eax", "fnsave dword [esp]",
                "section .text\nfirst: ret\nsection .data\nsecond: dw second-first"))
            assertThrows(ParseException.class, () -> AsmNasmParser.parse(expand(input), target));
    }

    @Test
    @Tag("native")
    void win32PlayerInputs(@TempDir final Path dir) throws Exception {
        for (final var input : List.of("""
                section .data
                    dw patch_0 - patches_data
                patches_data:
                    db 1
                patch_0:
                    db 0
                """, """
                section .text
                render:
                    sub esp, 108
                    fnsave [esp]
                    frstor [esp]
                    add esp, 108
                    ret
                """, """
                %macro emit_bytes 1-*
                    %rep %0
                        db %1
                        %rotate 1
                    %endrep
                %endmacro
                section .data
                emit_bytes 1, 2
                """, """
                %macro outer 3
                    %rotate -4
                    inner %1, %2
                    db %1, %2, %3
                %endmacro
                %macro inner 2
                    %rotate 1
                    db %1
                %endmacro
                section .data
                outer 1, 2, 3
                """)) {
            compare(dir, BITS32, AsmNasmFormat.WIN32, input);
            final var path = Files.writeString(dir.resolve("repro.asm"), input);
            assertEquals(0, AsmCli.run(new String[]{path.toString(), "--format", "win32", "--features",
                    "x87", "--goal", "size", "--relocatable-code", "--output-mode", "expanded", "--preview"},
                    System.out, System.err));
        }
    }

    private static void compare(final Path dir, final AsmMode mode, final AsmNasmFormat format,
                                final String source) throws Exception {
        final var target = new AsmTarget(mode, Set.of(AsmFeature.X87, AsmFeature.SSE2));
        final var program = AsmNasmParser.parse(expand(source), target).program();
        final var generated = AsmNasmWriterVisitor.generate(program, format);
        assertArrayEquals(assemble(dir, format, source), assemble(dir, format, generated), generated);
    }

    static byte[] assemble(final Path dir, final AsmNasmFormat format, final String text) throws Exception {
        return assemble(dir, format, text, StandardCharsets.UTF_8);
    }

    @Test
    @Tag("native")
    void dataEncodingAndLabelOffsets(@TempDir final Path dir) throws Exception {
        final var utf = StandardCharsets.UTF_8;
        final var legacy = Charset.forName("windows-1252");
        for (final var charset : List.of(utf, legacy)) {
            final var text = "bits 32\nsection .data\ndb 'å'\n%include \"data.inc\"\ndb item\nafter: dd after\n";
            Files.writeString(dir.resolve("data.inc"), "%define item 'å'\ndb 'å'\n", legacy);
            final var options = new AsmPreprocessorVisitor.Options(Map.of(), List.of(), legacy, 64, 4096);
            final var original = assemble(dir, AsmNasmFormat.WIN32, text, charset);
            final var file = AsmSourceFile.read(dir.resolve("module.asm"), charset);
            final var expansion = AsmPreprocessorVisitor.preprocess(file, options);
            final var decoded = AsmSourceFile.parse(file.path(), text);
            assertEquals(charset.equals(utf), expansion.sameContent(AsmPreprocessorVisitor.preprocess(decoded, options)));
            final var program = AsmNasmParser.parse(expansion, new AsmTarget(BITS32, Set.of())).program();
            final var generated = AsmNasmWriterVisitor.generate(program, AsmNasmFormat.WIN32);
            assertArrayEquals(original, assemble(dir, AsmNasmFormat.WIN32, generated), generated);
        }
    }

    private static byte[] assemble(final Path dir, final AsmNasmFormat format, final String text,
                                   final Charset charset) throws Exception {
        Files.writeString(dir.resolve("module.asm"), text, charset);
        final var process = new ProcessBuilder(System.getenv().getOrDefault("NASM_EXE", "nasm"),
                "-Werror", "-f", format.format(), "-o", "module.obj", "module.asm")
                .directory(dir.toFile()).redirectErrorStream(true).start();
        final var diagnostics = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), diagnostics + text);
        final var bytes = Files.readAllBytes(dir.resolve("module.obj"));
        if (format != AsmNasmFormat.BIN) Arrays.fill(bytes, 4, 8, (byte) 0); // COFF timestamp
        return bytes;
    }
}

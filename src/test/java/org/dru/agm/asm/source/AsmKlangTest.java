package org.dru.agm.asm.source;

import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.verification.AsmVerification;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmKlangTest {
    private static final AsmTarget TARGET = new AsmTarget(AsmMode.BITS32, Set.of(AsmFeature.X87, AsmFeature.CMOV));
    private static final Path FILES = Path.of(".local/4klang").toAbsolutePath();

    @Test
    void structuresAndDefinitions() {
        final var file = AsmSourceFile.parse(Path.of("unit.asm"), """
                %define ATTAC(val) val
                %define EMPTY(x)
                %macro emit 2
                    db %1, %2,
                %endmacro
                struc go4kENV_val
                    .attac resd 1
                    .rest resd 3
                    .gain resd 1
                    .size
                endstruc
                count equ go4kENV_val.size / 4
                mov eax, [esi-(go4kENV_val.size-go4kENV_val.gain)/4]
                section .params data align=1
                EMPTY(1)
                emit ATTAC(count), ATTAC((2+3))
                """);
        final var program = AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), TARGET).program();
        final var values = program.symbols().constants();
        assertEquals(0L, values.get("go4kENV_val.attac"));
        assertEquals(16L, values.get("go4kENV_val.gain"));
        assertEquals(20L, values.get("go4kENV_val.size"));
        assertEquals(20L, values.get("go4kENV_val_size"));
        assertEquals(5L, values.get("count"));
        assertEquals(1, program.sections().getLast().section().alignment());
        final var generated = AsmNasmWriterVisitor.generate(program, AsmNasmFormat.WIN32);
        assertTrue(generated.contains("esi-1"), generated);
    }

    @Test
    void forwardEquAndMacroTrace() {
        final var file = AsmSourceFile.parse(Path.of("module.asm"), "a equ b+2\nb equ -1\nmov eax,a");
        final var program = AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), TARGET).program();
        assertEquals(1L, program.symbols().constants().get("a"));
        final var bad = AsmSourceFile.parse(Path.of("module.asm"), "%define BAD(x) x+missing\nmov eax,BAD(3)");
        final var error = assertThrows(AsmNasmParser.ParseException.class,
                () -> AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(bad), TARGET));
        assertEquals(2, error.line().origin().line());
        assertEquals(1, error.line().trace().getFirst().definition().line());
        assertEquals(2, error.line().trace().getFirst().invocation().line());
    }

    @Test
    void conditionalAndStackEffects() {
        final var file = AsmSourceFile.parse(Path.of("effects.asm"), """
                pushad
                popad
                fcmovb st0,st1
                fist dword [esp]
                fistp dword [esp]
                rep stosd
                loopne next
                next: ret
                """);
        final var expansion = AsmPreprocessorVisitor.preprocess(file);
        assertThrows(AsmNasmParser.ParseException.class,
                () -> AsmNasmParser.parse(expansion, new AsmTarget(AsmMode.BITS32, Set.of(AsmFeature.X87))));
        final var program = AsmNasmParser.parse(expansion, TARGET).program();
        final var effects = program.sections().getFirst().children().stream()
                .filter(AsmInstructionNode.class::isInstance).map(AsmInstructionNode.class::cast)
                .map(node -> AsmEffects.analyze(node, TARGET)).toList();
        assertTrue(effects.get(0).writesMemory());
        assertTrue(effects.get(1).readsMemory());
        assertTrue(effects.get(2).flagsRead().contains(AsmEffects.Flag.CF));
        assertEquals(0, effects.get(3).x87Delta());
        assertEquals(-1, effects.get(4).x87Delta());
        assertTrue(effects.get(5).writes().contains(AsmRegister.EDI));
        assertTrue(effects.get(6).writes().contains(AsmRegister.ECX));
        assertTrue(effects.get(6).flagsRead().contains(AsmEffects.Flag.ZF));
        assertSame(program, AsmJumpOptimizationVisitor.optimize(program));
    }

    @Test
    void rejectsUnsupportedForms() {
        for (final var line : List.of("fist qword [esp]", "fimul byte [eax]", "fcmovb st1,st0",
                "bt dword [eax],ax", "loopne eax", "rep lodsd", "pushad eax", "cmp al,dword 4")) {
            final var file = AsmSourceFile.parse(Path.of("invalid.asm"), line);
            assertThrows(AsmNasmParser.ParseException.class,
                    () -> AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), TARGET), line);
        }
    }

    @Test
    void invalidDeclarations() {
        for (final var text : List.of("struc T\n.x resd 1", "struc T\n.x resb 1\n.x\nendstruc",
                "a equ b\nb equ a", "struc T\n.x resb missing\nendstruc", "section .x code align=3",
                "struc T\n.x resb -1\nendstruc", "a equ 1\na: nop")) {
            final var file = AsmSourceFile.parse(Path.of("errors.asm"), text);
            assertThrows(AsmNasmParser.ParseException.class,
                    () -> AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), TARGET), text);
        }
    }

    @Test
    @Tag("optional")
    void roundTrip(@TempDir final Path dir) throws Exception {
        Assumptions.assumeTrue(Files.exists(FILES.resolve("4klang.asm")), "Local 4klang files missing");
        final var original = Files.createDirectory(dir.resolve("original"));
        for (final var name : List.of("4klang.asm", "4klang.inc"))
            Files.copy(FILES.resolve(name), original.resolve(name));
        final var input = original.resolve("4klang.asm");
        final var source = AsmSourceFile.read(input, UTF_8);
        for (final boolean sections : List.of(false, true)) {
            final var standalone = Files.createDirectory(dir.resolve("expanded-" + sections));
            final var options = new AsmPreprocessorVisitor.Options(
                    sections ? Map.of("USE_SECTIONS", "1") : Map.of(), List.of());
            final var expansion = AsmPreprocessorVisitor.preprocess(source, options);
            final var fields = expansion.lines().stream()
                    .filter(line -> line.origin().line() == 118 && line.origin().file().endsWith("4klang.inc"))
                    .toList();
            assertEquals(".attac resd 1", fields.getFirst().text());
            final var program = AsmNasmParser.parse(expansion, TARGET).program();
            final var output = standalone.resolve("4klang.asm");
            Files.writeString(output, AsmNasmWriterVisitor.generate(program, AsmNasmFormat.WIN32));
            nasm(original, sections, true);
            compareExpansion(expansion, Files.readAllLines(original.resolve("expanded.txt")));
            nasm(original, sections, false);
            nasm(standalone, false, false);
            compare(original, standalone);
            final var optimizer = new AsmFileOptimizer(TARGET, AsmNasmFormat.WIN32, options,
                    AsmSourceOptimizer.Output.PRESERVE, AsmOptimizationGoal.BALANCED, AsmProcessor.SKYLAKE);
            final var saved = original.resolve("preserved.asm");
            final var report = optimizer.save(input, saved);
            assertFalse(report.skipped().isEmpty());
            assertEquals(AsmVerification.Verdict.INCONCLUSIVE, report.verification().verdict());
            assertArrayEquals(source.bytes(), Files.readAllBytes(saved));
            final var args = new ArrayList<>(List.of(input.toString(), "--features", "x87,cmov", "--preview"));
            if (sections) args.addAll(List.of("-D", "USE_SECTIONS=1"));
            final var log = new ByteArrayOutputStream();
            try (final var stream = new PrintStream(log)) {
                assertEquals(0, AsmCli.run(args.toArray(String[]::new), stream, stream), log::toString);
            }
            args.remove("--preview");
            args.addAll(List.of("--output-mode", "expanded", "-o", output.toString()));
            try (final var stream = new PrintStream(log)) {
                assertEquals(0, AsmCli.run(args.toArray(String[]::new), stream, stream), log::toString);
            }
            nasm(standalone, false, false);
            compare(original, standalone);
            for (final var name : List.of("4klang.asm", "4klang.inc"))
                assertEquals(-1L, Files.mismatch(FILES.resolve(name), original.resolve(name)));
        }
    }

    @Test
    @Tag("optional")
    void localSize(@TempDir final Path dir) throws Exception {
        Assumptions.assumeTrue(Files.exists(FILES.resolve("4klang.asm")), "Local 4klang files missing");
        final var reference = Files.createDirectory(dir.resolve("reference"));
        final var generated = Files.createDirectory(dir.resolve("generated"));
        final var input = FILES.resolve("4klang.asm");
        Files.copy(FILES.resolve("4klang.inc"), reference.resolve("4klang.inc"));
        final var expected = Files.readString(input)
                .replaceFirst("mov\\s+edi, go4k_synth_wrk\\s+add\\s+edi, go4k_instrument.size",
                        "mov edi, go4k_synth_wrk + go4k_instrument.size")
                .replaceAll("word \\[VAL-2\\], (FST_ADD|FST_POP)", "byte [VAL-1], ($1 >> 8)")
                .replaceAll("jmp\\s+short go4kUpdateInstrument_done", "");
        Files.writeString(reference.resolve("4klang.asm"), expected);
        for (final boolean sections : List.of(false, true)) {
            final var options = new AsmPreprocessorVisitor.Options(
                    sections ? Map.of("USE_SECTIONS", "1") : Map.of(), List.of());
            final var job = new AsmFileOptimizer(TARGET, AsmNasmFormat.WIN32, options,
                    AsmSourceOptimizer.Output.EXPANDED, AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE,
                    new AsmLocalSize.Contract(true, true, -1));
            final var output = generated.resolve("4klang.asm");
            final var strict = new AsmFileOptimizer(TARGET, AsmNasmFormat.WIN32, options,
                    AsmSourceOptimizer.Output.EXPANDED, AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE,
                    new AsmLocalSize.Contract(false, false, -1)).preview(input, output);
            assertEquals(3913, strict.after().bytes());
            assertEquals(4, strict.skipped().stream().filter(s -> s.reason().contains("test-byte")).count());
            final var preserved = new AsmFileOptimizer(TARGET, AsmNasmFormat.WIN32, options,
                    AsmSourceOptimizer.Output.PRESERVE, AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE,
                    new AsmLocalSize.Contract(true, true, -1)).preview(input, null);
            assertEquals("", preserved.diff());
            final var report = job.save(input, output);
            System.out.println(report.details());
            assertEquals(3921, report.before().bytes());
            assertEquals(3905, report.after().bytes(), () -> report.skipped().toString());
            assertTrue(report.details().contains("symbol-add total saved 6 bytes"));
            assertTrue(report.details().contains("test-byte total saved 8 bytes"));
            assertTrue(report.details().contains("fallthrough total saved 2 bytes"));
            assertTrue(report.details().stream().anyMatch(s -> s.contains("go4k_synth_commands [0..255] targets 13")
                    && s.contains("unknown=true")));
            assertEquals(AsmVerification.Verdict.INCONCLUSIVE, report.verification().verdict());
            nasm(reference, sections, false);
            nasm(generated, false, false);
            compare(reference, generated);
            final var again = job.preview(output, null);
            assertEquals(again.before().bytes(), again.after().bytes());
            assertEquals("", again.diff());
        }
    }

    // Compare active statements. NASM expands STRUC/ENDSTRUC to ABSOLUTE, EQU and section restoration.
    private static void compareExpansion(final AsmExpansion expansion, final List<String> nasm) {
        final var expected = new ArrayList<String>();
        boolean restoring = false;
        boolean structureName = false;
        for (final var line : nasm) {
            if (line.isBlank() || line.startsWith("%line ")) continue;
            if (line.equals("[absolute 0]")) {
                structureName = true;
            } else if (structureName) {
                expected.add("struc" + line.strip().replace(":", ""));
                structureName = false;
            } else if (line.contains("_size equ ($-")) {
                expected.add("endstruc");
                restoring = true;
            } else if (line.equals("[warning pop]")) {
                restoring = false;
            } else if (!restoring) {
                final var text = line.startsWith("[") ? line.substring(1, line.length() - 1) : line;
                expected.add(text.replaceAll("\\s+", ""));
            }
        }
        final var actual = expansion.lines().stream().map(line -> line.text().replace(" ", "")).toList();
        assertIterableEquals(expected, actual);
    }

    private static void nasm(final Path dir, final boolean sections, final boolean expand) throws Exception {
        final var args = new ArrayList<>(List.of(System.getenv().getOrDefault("NASM_EXE", "nasm"), "-f", "win32"));
        if (sections) args.add("-DUSE_SECTIONS=1");
        if (expand) args.add("-E");
        args.addAll(List.of("-o", expand ? "expanded.txt" : "module.obj", "4klang.asm"));
        final var builder = new ProcessBuilder(args).directory(dir.toFile()).redirectErrorStream(true);
        builder.environment().remove("NASMENV");
        final var process = builder.start();
        final var diagnostic = new String(process.getInputStream().readAllBytes(), UTF_8);
        assertEquals(0, process.waitFor(), diagnostic);
        if (!diagnostic.isBlank()) System.out.print(diagnostic);
    }

    private static ByteBuffer object(final Path dir) throws IOException {
        return ByteBuffer.wrap(Files.readAllBytes(dir.resolve("module.obj"))).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static String name(final ByteBuffer b, final int at) {
        final boolean indirect = b.getInt(at) == 0;
        final int start = indirect ? b.getInt(8) + b.getInt(12) * 18 + b.getInt(at + 4) : at;
        int end = start;
        while ((indirect || end < start + 8) && b.get(end) != 0) end++;
        return new String(b.array(), start, end - start, US_ASCII);
    }

    private static Map<Integer, String> symbols(final ByteBuffer b) {
        final var table = new HashMap<Integer, String>();
        for (int i = 0; i < b.getInt(12);) {
            final int at = b.getInt(8) + i * 18;
            table.put(i, name(b, at) + " " + HexFormat.of().formatHex(b.array(), at + 8, at + 18));
            i += 1 + Byte.toUnsignedInt(b.get(at + 17));
        }
        return table;
    }

    static void compare(final Path original, final Path standalone) throws IOException {
        compare(original, standalone, false);
    }

    static void compare(final Path original, final Path standalone, final boolean macroLocals) throws IOException {
        final var a = object(original);
        final var b = object(standalone);
        assertEquals(a.getInt(0), b.getInt(0));
        final var left = symbols(a);
        final var right = symbols(b);
        if (macroLocals) {
            for (final var table : List.of(left, right))
                table.replaceAll((index, symbol) -> symbol.replaceFirst("^[.][.]@[0-9]+[.]", "..@."));
        }
        for (int i = 0; i < a.getShort(2); i++) {
            final int h = 20 + i * 40;
            final var section = name(a, h);
            assertEquals(section, name(b, h));
            assertEquals(a.getInt(h + 36), b.getInt(h + 36), section);
            final int size = a.getInt(h + 16);
            assertEquals(size, b.getInt(h + 16), section);
            final int x = a.getInt(h + 20);
            final int y = b.getInt(h + 20);
            assertEquals(x == 0, y == 0, section);
            if (x != 0) assertEquals(-1, Arrays.mismatch(a.array(), x, x + size, b.array(), y, y + size), section);
            assertEquals(a.getShort(h + 32), b.getShort(h + 32), section);
            for (int j = 0; j < a.getShort(h + 32); j++) {
                final int p = a.getInt(h + 24) + j * 10;
                final int q = b.getInt(h + 24) + j * 10;
                assertEquals(a.getInt(p), b.getInt(q), section);
                assertEquals(a.getShort(p + 8), b.getShort(q + 8), section);
                assertEquals(left.get(a.getInt(p + 4)), right.get(b.getInt(q + 4)), section);
            }
        }
        assertEquals(left.values().stream().sorted().toList(), right.values().stream().sorted().toList());
    }
}

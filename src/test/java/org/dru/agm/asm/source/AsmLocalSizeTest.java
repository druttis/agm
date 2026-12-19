package org.dru.agm.asm.source;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.verification.AsmVerification.Verdict.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmLocalSizeTest {
    private static final AsmTarget TARGET = new AsmTarget(AsmMode.BITS32, Set.of(AsmFeature.X87));
    private static final AsmLocalSize.Contract STRICT = new AsmLocalSize.Contract(false, false, -1);
    private static final AsmLocalSize.Contract RAM = new AsmLocalSize.Contract(true, true, -1);

    private static AsmProgramNode parse(final String text) {
        final var file = AsmSourceFile.parse(Path.of("test.asm"), text);
        return AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), TARGET).program();
    }

    private static AsmLocalSize.Trial trial(final String text, final AsmLocalSize.Contract contract) {
        return AsmLocalSize.analyze(parse(text), contract).getFirst();
    }

    @Test
    void unknownCallsAndFixedAddresses() {
        assertEquals(PROVED, trial("call eax\nmov ebx,ebx\nret", STRICT).verdict());
        assertEquals(COUNTEREXAMPLE, trial("test word [esi-2],16384\ncall eax\nret", RAM).verdict());
        assertEquals(INCONCLUSIVE, trial("start: mov eax,eax\njmp start+1", STRICT).verdict());
        assertEquals(INCONCLUSIVE, trial("start: mov eax,eax\nmov eax,[start]\nret", STRICT).verdict());
        assertTrue(AsmLocalSize.analyze(parse("mov ebx,eax\njmp eax"), STRICT).isEmpty());
        assertTrue(AsmLocalSize.analyze(parse("jmp next\nnop\nnext: ret"), STRICT).isEmpty());
    }

    @Test
    void liveFlagsAndWidths() {
        final var high = "test word [esi-2],0x4000\n";
        assertEquals(COUNTEREXAMPLE, trial(high + "jp end\nend: ret", RAM).verdict());
        assertEquals(COUNTEREXAMPLE, trial("test word [esi],128\njs end\nend: ret", RAM).verdict());
        assertEquals(PROVED, trial(high + "js end\nend: ret", RAM).verdict());
        assertEquals(PROVED, trial("test word [esi],1\nret", RAM).verdict());
        assertEquals(COUNTEREXAMPLE, trial(high + "ret", new AsmLocalSize.Contract(true, false, -1)).verdict());
        assertTrue(AsmLocalSize.analyze(parse("test word [esi],257\nret"), RAM).isEmpty());
        assertEquals(INCONCLUSIVE, trial("test word [bx],256\nret", RAM).verdict());
        for (final int mask : List.of(16384, 32768)) {
            final var result = trial("test word [esi-2]," + mask + "\njz done\ndone: ret", RAM);
            final var test = (AsmInstructionNode) result.candidate().sections().getFirst().children().getFirst();
            assertEquals("test byte [esi-1], " + (mask >>> 8),
                    AsmNasmWriterVisitor.instruction(test, AsmMode.BITS32).strip());
            for (int w = 0; w <= 65535; w++)
                assertEquals((w & mask) == 0, ((w >>> 8) & (mask >>> 8)) == 0);
        }
    }

    @Test
    void pageBoundaryWrapAndDeviceMemoryRequireAContract() {
        final var text = "test word [esi],0x8000\nret";
        for (final long address : List.of(4095L, 0xffff_ffffL, 0xfee00000L)) {
            final long high = (address + 1) & 0xffff_ffffL;
            final var image = AsmMemoryImage.UNMAPPED.map(high, new byte[]{1}, true, false);
            assertFalse(image.at(address).readable());
            assertTrue(image.at(high).readable());
            assertEquals(INCONCLUSIVE, trial(text, STRICT).verdict());
        }
    }

    private static AsmDispatchTables.Targets table(final String index, final String entries, final String type) {
        final var graph = AsmControlFlow.build(parse(index + "\ncall dword [eax*4+table]\nret\na: ret\nb: ret\n"
                + "section .ptr " + type + "\ntable: dd " + entries));
        return AsmDispatchTables.analyze(graph).sites().values().iterator().next();
    }

    @Test
    void dispatchBoundsAndHoles() {
        final var complete = table("and eax,1", "a,b", "rdata");
        assertEquals(2, complete.known().size());
        assertFalse(complete.unknown());
        assertTrue(table("and eax,1", "a", "rdata").unknown());
        assertTrue(table("and eax,1", "a,0", "rdata").unknown());
        assertTrue(table("and eax,1", "a,b", "data").unknown());
        assertTrue(table("nop", "a,b", "rdata").unknown());
        final var jump = parse("and eax,1\njmp dword [eax*4+ptrs]\na: ret\nb: ret\nsection .rdata\nptrs dd a,b");
        assertFalse(AsmDispatchTables.analyze(AsmControlFlow.build(jump)).sites().get(1).unknown());
        assertEquals(1, table("mov eax,1", "a,b", "rdata").known().size());
    }

    @Test
    void identicalTailsOnly() {
        final var code = "global a,b\na: mov eax,12345\nret\nb: mov eax,12345\nret";
        final var merged = trial(code, STRICT);
        assertEquals("shared-tail", merged.rule());
        assertEquals(2, merged.candidate().symbols().symbols().size());
        assertTrue(AsmLocalSize.analyze(merged.candidate(), STRICT).isEmpty());
        assertTrue(AsmLocalSize.analyze(parse(code + " 4"), STRICT).isEmpty());
        assertTrue(AsmLocalSize.analyze(parse(code.replace("12345", "[esp]")), STRICT).isEmpty());
    }

    @Test
    void x87NeedsKnownStackAndUnobservedStatus() {
        final var code = "fxch st1\nfxch st1\nnop";
        assertEquals(INCONCLUSIVE, trial(code, STRICT).verdict());
        assertEquals(INCONCLUSIVE, trial(code, new AsmLocalSize.Contract(false, false, 1)).verdict());
        final var proven = trial(code, new AsmLocalSize.Contract(false, false, 2));
        assertEquals(PROVED, proven.verdict());
        assertTrue(AsmLocalSize.analyze(proven.candidate(), STRICT).isEmpty());
        assertTrue(AsmLocalSize.analyze(parse("fxch st1\nfxch st2"), STRICT).isEmpty());
    }

    @Test
    void exchangePreservesPrecisionAndRounding() {
        final var pair = parse("fxch st1\nfxch st1");
        final var result = trial("fxch st1\nfxch st1", new AsmLocalSize.Contract(false, false, 2));
        final var input = AsmEmulator.State.random(29);
        final var slots = new ArrayList<>(AsmX87Emulator.State.empty(0).slots());
        slots.set(0, Optional.of(new AsmFloat80(16383, Long.MIN_VALUE + 1)));
        slots.set(1, Optional.of(new AsmFloat80(0x8000, 0)));
        for (final int precision : List.of(0, 2, 3)) {
            for (int rounding = 0; rounding < 4; rounding++) {
                final var initial = new AsmX87Emulator.State(63 | precision << 8 | rounding << 10, 0, slots);
                final var left = AsmX87Emulator.run(pair, initial, input);
                final var right = AsmX87Emulator.run(result.candidate(), initial, input);
                assertEquals(AsmX87Emulator.Outcome.COMPLETE, left.outcome());
                assertEquals(left.outcome(), right.outcome());
                assertEquals(left.fpu(), right.fpu());
                assertEquals(left.memory(), right.memory());
            }
        }
        final var underflow = AsmX87Emulator.run(pair, AsmX87Emulator.State.empty(0), input);
        assertEquals(AsmX87Emulator.Outcome.EXCEPTION, underflow.outcome());
    }

    @Test
    @Tag("native")
    void measuredEdits(@TempDir final Path dir) throws Exception {
        final var job = new AsmFileOptimizer(TARGET, AsmNasmFormat.WIN32,
                new AsmPreprocessorVisitor.Options(Map.of(), List.of()), AsmSourceOptimizer.Output.PRESERVE,
                AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE, STRICT);
        final var input = dir.resolve("source.asm");
        final var out = dir.resolve("saved.asm");
        Files.writeString(input, "call eax\n  mov ebx,ebx ; keep\nret\n");
        assertEquals(2L, job.save(input, out).before().bytes() - job.preview(out, null).before().bytes());
        assertEquals("call eax\n   ; keep\nret\n", Files.readString(out));
        Files.writeString(input, "nop\nmov ebx,ebx\nalign 16\nret\n");
        final var report = job.preview(input, out);
        assertEquals(report.before().bytes(), report.after().bytes());
        assertTrue(report.skipped().getFirst().reason().contains("no net saving"));
        Files.writeString(input, "%define REG ebx\ncall eax\nmov REG,REG\nret\n");
        assertEquals("", job.preview(input, out).diff());
        Files.writeString(input, "global a,b\na: mov eax,12345\nret\nb: mov eax,12345\nret\n");
        final var expanded = new AsmFileOptimizer(TARGET, AsmNasmFormat.WIN32, job.options(),
                AsmSourceOptimizer.Output.EXPANDED, AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE, STRICT);
        final var tail = expanded.save(input, out);
        assertEquals(4, tail.before().bytes() - tail.after().bytes());
        assertEquals("", expanded.preview(out, null).diff());
    }
}

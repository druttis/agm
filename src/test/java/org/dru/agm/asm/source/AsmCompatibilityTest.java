package org.dru.agm.asm.source;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.source.AsmNasmParserTest.assemble;
import static org.dru.agm.asm.x86.AsmMode.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmCompatibilityTest {
    private static AsmProgramNode parse(final AsmMode mode, final String text, final AsmFeature... features) {
        final var file = AsmSourceFile.parse(Path.of("module.asm"), text);
        return AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), new AsmTarget(mode, Set.of(features))).program();
    }

    private static String sample(final String prefix) {
        return """
                start:
                    %1$slodsb
                    %1$slodsw
                    %1$slodsd
                    %1$sscasd
                    %1$srep stosd
                    %1$sloop start
                    %1$sloopz start
                    %1$sloopnz start
                    ret
                """.formatted(prefix);
    }

    @Test
    void implicitRegistersAndFlow() {
        for (final var mode : AsmMode.values()) {
            for (final var width : AsmAddressSize.values()) {
                final var source = sample("a" + width.bits() + " ");
                if (!mode.supportsAddressSize(width)) {
                    for (final var suffix : List.of("lodsd", "scasd", "rep stosd", "loopne start"))
                        assertThrows(AsmNasmParser.ParseException.class,
                                () -> parse(mode, "start: a" + width.bits() + " " + suffix));
                    continue;
                }
                final var p = parse(mode, source);
                final var graph = AsmControlFlow.build(p);
                final var sites = graph.sites();
                final var si = switch (width) { case BITS16 -> SI; case BITS32 -> ESI; case BITS64 -> RSI; };
                final var di = switch (width) { case BITS16 -> DI; case BITS32 -> EDI; case BITS64 -> RDI; };
                final var cx = switch (width) { case BITS16 -> CX; case BITS32 -> ECX; case BITS64 -> RCX; };
                for (int i = 0; i < 3; i++) {
                    final var e = sites.get(i).effects();
                    assertEquals(Set.of(si), e.reads());
                    assertEquals(Set.of(si, List.of(AL, AX, EAX).get(i)), e.writes());
                    assertTrue(e.readsMemory());
                    assertEquals(Set.of(Flag.DF), e.flagsRead());
                }
                final var scan = sites.get(3).effects();
                assertEquals(Set.of(EAX, di), scan.reads());
                assertEquals(Set.of(di), scan.writes());
                assertEquals(AsmEffects.ARITHMETIC, scan.flagsWritten());
                final var repeat = sites.get(4).effects();
                assertEquals(Set.of(EAX, di, cx), repeat.reads());
                assertEquals(Set.of(di, cx), repeat.writes());
                assertTrue(repeat.writesMemory());
                for (int i = 5; i <= 7; i++) {
                    final var loop = sites.get(i);
                    assertEquals(Set.of(cx), loop.effects().reads());
                    assertEquals(Set.of(cx), loop.effects().writes());
                    assertEquals(i == 5 ? Set.of() : Set.of(Flag.ZF), loop.effects().flagsRead());
                    assertTrue(loop.effects().flagsWritten().isEmpty());
                    assertEquals(Set.of(0, i + 1), Set.copyOf(loop.successors()));
                }
                assertTrue(graph.layoutSensitive());
                assertSame(p, AsmOptimizer.optimize(p));
            }
        }
    }

    @Test
    void rejectInvalidForms() {
        for (final var text : List.of("a32 nop", "a16 fninit", "lodsd eax", "rep stosd eax",
                "a16 loopne ecx", "a16 a32 lodsd", "fninit st0", "push missing"))
            assertThrows(AsmNasmParser.ParseException.class, () -> parse(BITS32, text, AsmFeature.X87), text);
        assertThrows(AsmNasmParser.ParseException.class, () -> parse(BITS32, "fninit"));
        assertThrows(AsmNasmParser.ParseException.class, () -> parse(BITS64, "here: push here"));
    }

    @Test
    void stringExecutionUsesAddressWidth() {
        final var registers = new ArrayList<>(Collections.nCopies(16, 0L));
        registers.set(ESI.index(), 0x1234_fffeL);
        registers.set(EDI.index(), 0x4321_fffeL);
        registers.set(ECX.index(), 0x10001L);
        final var memory = AsmMemoryImage.UNMAPPED.map(65534, new byte[]{1, 2, 3, 4}, true, true);
        final var input = new AsmEmulator.State(registers, Map.of(Flag.DF, false), memory, null);
        final var graph = AsmControlFlow.build(parse(BITS32, "a16 lodsd\na16 rep stosd"));
        final var loaded = AsmEmulator.runString(graph.program().target(), graph.sites().getFirst().node(), input, 1);
        assertEquals(0x04030201L, loaded.state().registers().get(EAX.index()));
        assertEquals(0x12340002L, loaded.state().registers().get(ESI.index()));
        final var stored = AsmEmulator.runString(graph.program().target(), graph.sites().getLast().node(), input, 1);
        assertEquals("#end", stored.exit());
        assertEquals(0x43210002L, stored.state().registers().get(EDI.index()));
        assertEquals(0x10000L, stored.state().registers().get(ECX.index()));
        final var wide = AsmControlFlow.build(parse(BITS64, "rep stosd\na32 rep stosd"));
        registers.set(RCX.index(), Long.MIN_VALUE);
        final var high = new AsmEmulator.State(registers, Map.of(Flag.DF, false));
        assertTrue(AsmEmulator.runString(wide.program().target(), wide.sites().getFirst().node(), high, 1).inconclusive());
        assertEquals(0, AsmEmulator.runString(wide.program().target(), wide.sites().getLast().node(), high, 1).steps());
    }

    @Test
    void optimizationsRespectAddressSizeAndConditionalWrites() {
        final var p = parse(BITS32, "jnz second\na16 lodsd\nret\nsecond: a32 lodsd\nret");
        assertSame(p, AsmOptimizer.optimize(p));
        final var graph = AsmControlFlow.build(parse(BITS64, "mov rdi,-1\nrep a32 stosd\nret"));
        assertTrue(AsmLiveness.analyze(graph).before().get(1).registers().contains(RDI));
        assertEquals(Set.of(0, 1), AsmReachingDefinitions.analyze(graph).after().get(1).register(RDI));
        assertEquals(0, AsmValues.analyze(graph).after().get(1).bits(RDI).zeros());
    }

    @Test
    void initializeFpuAndPushAddress() {
        final var p = parse(BITS32, "fld1\nfninit", AsmFeature.X87);
        final var graph = AsmControlFlow.build(p);
        assertEquals(AsmEffects.FpuState.X87_RESET, graph.sites().getLast().effects().fpuState());
        final var stack = AsmX87Stack.analyze(graph, 2);
        assertEquals(new AsmX87Stack.State(AsmX87Stack.Status.KNOWN, List.of()), stack.after().get(1));
        final var result = AsmX87Emulator.run(p, AsmX87Emulator.State.empty(0x0b7f), AsmEmulator.State.random(1));
        assertEquals(AsmX87Emulator.State.empty(0x037f), result.fpu());
        final var pending = new AsmX87Emulator.State(0x037e, 0x81, result.fpu().slots());
        final var reset = AsmX87Emulator.run(parse(BITS32, "fninit", AsmFeature.X87),
                pending, AsmEmulator.State.random(2));
        assertEquals(AsmX87Emulator.Outcome.COMPLETE, reset.outcome());
        assertEquals(result.fpu(), reset.fpu());
        final var denied = new AsmEmulator.State(Collections.nCopies(16, 0L), Map.of(), AsmMemoryImage.UNMAPPED, null);
        final var fault = AsmX87Emulator.run(parse(BITS32, "fld dword [eax]\nfninit", AsmFeature.X87),
                AsmX87Emulator.State.empty(0x0b7f), denied);
        assertEquals(AsmX87Emulator.Outcome.MEMORY_FAULT, fault.outcome());
        assertEquals(0x0b7f, fault.fpu().control());
        assertEquals(0, fault.completed());
        final var address = parse(BITS32, "extern item\npush item");
        final var push = AsmControlFlow.build(address).sites().getFirst().effects();
        assertTrue(push.writesMemory());
        assertFalse(push.readsMemory());
        assertEquals(Set.of(ESP), push.writes());
        assertEquals(AsmSymbolAnalysisVisitor.Use.ADDRESS,
                AsmSymbolAnalysisVisitor.analyze(address).references().getFirst().use());
    }

    @Test
    @Tag("native")
    void roundTripAllModes(@TempDir final Path dir) throws Exception {
        for (final var mode : AsmMode.values()) {
            final var format = switch (mode) {
                case BITS16 -> AsmNasmFormat.BIN;
                case BITS32 -> AsmNasmFormat.WIN32;
                case BITS64 -> AsmNasmFormat.WIN64;
            };
            for (final var prefix : List.of("", "a16 ", "a32 ", "a64 ")) {
                if (prefix.equals("a16 ") && mode == BITS64 || prefix.equals("a64 ") && mode != BITS64) continue;
                final var source = "bits " + mode.defaultAddressSize().bits() + "\nsection .text\n"
                        + sample(prefix) + "rep " + prefix + "stosd\n"
                        + (mode == BITS64 ? "" : "push start\n") + "fninit\n";
                final var generated = AsmNasmWriterVisitor.generate(parse(mode, source, AsmFeature.X87), format);
                assertArrayEquals(assemble(dir, format, source), assemble(dir, format, generated), generated);
            }
        }
    }

    @Test
    @Tag("native")
    void macroExampleWithoutOptimization(@TempDir final Path dir) throws Exception {
        Files.copy(Path.of("examples/include/copies.inc"), dir.resolve("copies.inc"));
        final var example = Files.readString(Path.of("examples/optimize.asm"));
        for (final var defines : List.of("", "%define FAST 1\n")) {
            final var source = defines + example;
            final var file = AsmSourceFile.parse(dir.resolve("module.asm"), source);
            final var program = AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file),
                    new AsmTarget(BITS32, Set.of())).program();
            final var generated = AsmNasmWriterVisitor.generate(program, AsmNasmFormat.WIN32);
            assertArrayEquals(assemble(dir, AsmNasmFormat.WIN32, source),
                    assemble(dir, AsmNasmFormat.WIN32, generated), generated);
        }
    }

    @Test
    @Tag("native")
    void win32DriverWithRelocations(@TempDir final Path dir) throws Exception {
        final var fixture = Files.readString(Path.of("src/test/resources/klang/render.asm"));
        for (final var defines : List.of("", "%define USE_SECTIONS 1\n")) {
            final var source = defines + fixture;
            final var generated = AsmNasmWriterVisitor.generate(parse(BITS32, source, AsmFeature.X87), AsmNasmFormat.WIN32);
            assertArrayEquals(assemble(dir, AsmNasmFormat.WIN32, source),
                    assemble(dir, AsmNasmFormat.WIN32, generated), generated);
        }
    }
}

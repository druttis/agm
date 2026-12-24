package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.source.*;
import org.dru.agm.asm.source.AsmNasmParser.FunctionRange;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.dru.agm.asm.verification.AsmSymbolic.Result.*;
import static org.dru.agm.asm.x86.AsmMode.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmCompressionTest {
    private static AsmProgramNode parse(final AsmMode mode, final String text, final FunctionRange... ranges) {
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("case.asm"), text));
        return AsmNasmParser.parse(input, new AsmTarget(mode, Set.of()), List.of(ranges)).program();
    }

    private static AsmProgramNode apply(final AsmProgramNode program, final String name) {
        return AsmCompressionPasses.passes(program).stream().filter(p -> p.name().equalsIgnoreCase(name))
                .findFirst().orElseThrow().transform().apply(program);
    }

    private static AsmSymbolic.Result check(final AsmProgramNode program, final String name) {
        final var next = apply(program, name);
        assertNotSame(program, next);
        return AsmModuleCheck.compare(program, next, Set.of(), Optional.empty()).result();
    }

    @Test
    void annealingHonorsTimeAndCancellationBeforeLaunchingTools(@org.junit.jupiter.api.io.TempDir final Path dir)
            throws Exception {
        final var program = parse(BITS32, "ret");
        final var tools = new AsmLinkedSize.Tools(List.of("unused"), List.of("unused"), 2, 1);
        final var strategy = AsmAnnealing.Strategy.ANNEAL;
        final var format = org.dru.agm.asm.codegen.nasm.AsmNasmFormat.WIN32;
        for (final boolean cancel : List.of(true, false)) {
            final var result = AsmAnnealing.search(program, format, Set.of(), strategy,
                    new AsmAnnealing.Budget(7, 10, 4, cancel ? Duration.ofMinutes(1) : Duration.ZERO),
                    tools, dir, 0, () -> cancel);
            assertEquals(cancel ? AsmAnnealing.Stop.CANCELLED : AsmAnnealing.Stop.TIME, result.stop());
            assertSame(program, result.program());
            assertEquals(0, result.links());
            assertTrue(result.best().isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> AsmAnnealing.search(program, format, Set.of(), strategy,
                new AsmAnnealing.Budget(7, 10, 1, Duration.ofMinutes(1)), tools, dir, 0, () -> false));
    }

    @Test
    void lifetimeRequiresDeadTemporaryAndSource() {
        final var p = parse(BITS32, "mov esi,7\nadd eax,esi\nmov esi,0\nmov edx,0\nret");
        final var next = AsmCompressionOrder.lifetime(p);
        assertNotSame(p, next);
        assertEquals(EQUIVALENT, AsmModuleCheck.compare(p, next, Set.of(), Optional.empty()).result());
        assertSame(next, AsmCompressionOrder.lifetime(next));
        for (final var body : List.of("add eax,esi\nmov edx,0", "add eax,esi\nmov esi,0",
                "add ax,si\nmov esi,0\nmov edx,0", "add al,dh\nadd eax,esi\nmov esi,0\nmov edx,0",
                "here: add eax,esi\nmov esi,0\nmov edx,0")) {
            final var blocked = parse(BITS32, "mov esi,7\n" + body + "\nret");
            assertSame(blocked, AsmCompressionOrder.lifetime(blocked), body);
        }
    }

    @Test
    void opcodeScheduleRespectsBarriersAndEffects() {
        final var p = parse(BITS32, "add eax,ecx\nmov edx,3\nret");
        final var sorted = AsmCompressionOrder.schedule(p);
        assertNotSame(p, sorted);
        assertEquals(EQUIVALENT, AsmModuleCheck.compare(p, sorted, Set.of(), Optional.empty()).result());
        assertSame(sorted, AsmCompressionOrder.schedule(sorted));
        for (final var body : List.of("sub eax,1\nadd edx,3", "add eax,ecx\nmov cl,1",
                "add eax,1\nmov edx,eax", "add eax,1\nmov ah,2", "add eax,1\nmov edx,[ebx]",
                "add eax,1\nhere: mov edx,3", "add eax,1\nalign 4\nmov edx,3")) {
            final var blocked = parse(BITS32, body + "\nret");
            assertSame(blocked, AsmCompressionOrder.schedule(blocked), body);
        }
    }

    @Test
    void shortBlocksPreserveEntrypointsAndFallthrough() {
        final var body = "jmp large\nlarge: mov eax,1\nret\nsmall: ret";
        final var p = parse(BITS32, body);
        final var next = AsmCompressionPasses.shortFirst(p);
        assertNotSame(p, next);
        assertSame(next, AsmCompressionPasses.shortFirst(next));
        assertEquals(EQUIVALENT, AsmModuleCheck.compare(p, next, Set.of(), Optional.empty()).result());
        for (final var text : List.of("global large\n" + body, body.replace("ret\nsmall", "small"),
                body.replace("mov eax,1", "align 4\nmov eax,1"))) {
            final var blocked = parse(BITS32, text);
            assertSame(blocked, AsmCompressionPasses.shortFirst(blocked));
        }
    }

    @Test
    void sectionOrderRequiresBothContractsAndMatchingAlignment() {
        final var text = "ret\nsection .one data align=4\na: dd 1,2\nb: dd 3\n"
                + "section .two data align=4\nc: dd 4\nd: dd 5\n";
        for (final var source : List.of(text, text.replace(".two data align=4", ".two data align=8"),
                text.replace("dd 5", "dd a"))) {
            final var p = parse(BITS32, source);
            final var symbols = Set.copyOf(p.symbols().symbols().values());
            for (final var movable : List.of(symbols, Set.of(p.symbols().symbols().get("a")))) {
                final var layout = new AsmMovableData(p, movable, AsmCompressedSize.Rules.SECTIONS);
                final var passes = new ArrayList<AsmOptimizer.Pass>();
                layout.configure(passes, p);
                final var next = passes.getFirst().transform().apply(p);
                if (source.equals(text) && movable.equals(symbols)) {
                    assertSame(p.sections().getLast(), next.sections().get(1));
                    assertEquals(p.sections(), layout.canonical(next).sections());
                } else assertSame(p, next);
            }
        }
    }

    @Test
    void independentMoveOrder() {
        final var p = parse(BITS32, "mov edx,4\nmov ecx,2\nmov eax,3\nret");
        for (final var pass : List.of("order-value", "order-register")) {
            assertEquals(EQUIVALENT, check(p, pass));
            final var sorted = apply(p, pass);
            assertSame(sorted, apply(sorted, pass));
            for (final var middle : List.of("mov cl,1", "mov eax,ecx", "mov eax,[ebx]", "point: mov eax,1")) {
                final var blocked = parse(BITS32, "mov ecx,2\n" + middle + "\nret");
                assertSame(blocked, apply(blocked, pass));
            }
        }
        assertEquals(EQUIVALENT, check(parse(BITS32,
                "mov esi,3\nmov edi,5\nlea eax,[esi+edi*2]\nmov esi,0\nmov edi,0\nret"), "swap-ESI-EDI"));
    }

    @Test
    void suffixLayoutRequiresIndependentObjects() {
        final var p = parse(BITS32, "ret\nsection .data data align=4\na: dd 258\nb: dd 3\nc: dd 513");
        final var layout = new AsmMovableData(p, Set.copyOf(p.symbols().symbols().values()));
        final var passes = new ArrayList<AsmOptimizer.Pass>();
        layout.addPasses(passes);
        final var next = passes.stream().filter(pass -> pass.name().equals("suffix-data"))
                .findFirst().orElseThrow().transform().apply(p);
        assertEquals("b", ((AsmLabelNode) next.sections().getLast().children().getFirst()).symbol().name());
        assertEquals(p.sections(), layout.canonical(next).sections());
    }

    @Test
    void registerAndSibChangesNeedIdenticalLiveOutputs() {
        final var p = parse(BITS32, "mov ecx,2\nmov edx,4\nlea eax,[ecx+edx*4+8]\nmov ecx,0\nmov edx,0\nret\n");
        assertEquals(EQUIVALENT, check(p, "swap-ECX-EDX"));
        assertEquals(DIFFERENT, check(parse(BITS32, "mov ecx,2\nmov al,cl\nret\n"), "swap-ECX-EDX"));
        assertEquals(DIFFERENT, check(parse(BITS32, "mov ecx,2\nadd eax,ecx\nret\n"), "swap-ECX-EDX"));
    }

    @Test
    void abiAndPrivateFramesControlSwapsAndInlining() {
        final var single = parse(BITS32, "global fn\nfn: mov ecx,17\nret\n", new FunctionRange("fn", null));
        final var abi = Optional.of(AsmAbi.WIN32_CDECL);
        assertEquals(EQUIVALENT, AsmModuleCheck.compare(single, apply(single, "swap-ECX-EDX"), Set.of(), abi).result());
        assertNotEquals(EQUIVALENT, AsmModuleCheck.compare(single, apply(single, "swap-ECX-EBX"), Set.of(), abi).result());
        final var caller = parse(BITS32, "global fn\nfn: call leaf\nret\nleaf: mov eax,7\nret\n",
                new FunctionRange("fn", "leaf"), new FunctionRange("leaf", null));
        final var inline = AsmOptimizer.optimizeFunctions(caller, Set.of());
        assertEquals(EQUIVALENT, AsmModuleCheck.compare(caller, inline, Set.of(), abi).result());
        assertEquals(DIFFERENT, AsmModuleCheck.compare(caller, inline,
                Set.of(caller.symbols().symbols().get("leaf")), abi).result());
    }

    @Test
    void testAndOrDifferOnUpperHalfInLongMode() {
        assertEquals(EQUIVALENT, check(parse(BITS32, "test eax,eax\nret\n"), "forms"));
        assertEquals(DIFFERENT, check(parse(BITS64, "test eax,eax\nret\n"), "forms"));
        assertEquals(EQUIVALENT, check(parse(BITS16, "or ax,ax\nret\n"), "forms"));
    }

    @Test
    void synthesizeOnesOnlyWhenFlagsAreOverwritten() {
        assertEquals(EQUIVALENT, check(parse(BITS64, "mov rax,-1\ntest rdx,rdx\nret\n"), "ones"));
        assertNotEquals(EQUIVALENT, check(parse(BITS64, "mov rax,-1\nret\n"), "ones"));
        final var narrow = parse(BITS64, "mov rax,4294967295\nret\n");
        assertSame(narrow, apply(narrow, "ones"));
    }

    @Test
    void reuseRequiresMatchingWidthAndValue() {
        assertEquals(EQUIVALENT, check(parse(BITS64, "mov rax,-1\nmov rdx,-1\nret\n"), "constants"));
        final var widths = parse(BITS64, "mov eax,-1\nmov rdx,-1\nret\n");
        assertSame(widths, apply(widths, "constants"));
        final var values = parse(BITS64, "mov rax,-1\nmov rdx,4294967295\nret\n");
        assertSame(values, apply(values, "constants"));
    }

    @Test
    void repeatOnlyClosedInstructionBodies() {
        final var first = new FunctionRange("first", "second");
        final var second = new FunctionRange("second", null);
        final var p = parse(BITS32, "first: jmp second\nsecond: add eax,1\nret\n", first, second);
        assertEquals(EQUIVALENT, check(p, "repeat"));
        final var loop = parse(BITS32, "first: jmp second\nsecond: jmp first\n", first, second);
        assertSame(loop, apply(loop, "repeat"));
    }

    @Test
    void clusterPreservesEntriesAndFallThrough() {
        final var prefix = "global first,second,third\nfirst: jmp third\nsecond: mov eax,2\n";
        final var suffix = "third: add eax,4\nret\n";
        assertEquals(EQUIVALENT, check(parse(BITS32, prefix + "ret\n" + suffix), "cluster"));
        final var fall = parse(BITS32, prefix + suffix);
        assertSame(fall, apply(fall, "cluster"));
        final var ranges = new FunctionRange[]{new FunctionRange("first", "second"),
                new FunctionRange("second", "third"), new FunctionRange("third", null)};
        assertEquals(EQUIVALENT, check(parse(BITS32, prefix + "ret\n" + suffix, ranges), "cluster"));
        final var open = parse(BITS32, prefix + suffix, ranges);
        assertSame(open, apply(open, "cluster"));
    }

    @Test
    void onlyIndependentWholeAlignedObjectsCanMove() {
        final var source = "section .text\nret\nsection .data data align=4\nfoo: dd 3\nbar: dd 1\n";
        final var p = parse(BITS32, source);
        final var symbols = Set.copyOf(p.symbols().symbols().values());
        final var passes = new ArrayList<AsmOptimizer.Pass>();
        new AsmMovableData(p, Set.of()).addPasses(passes);
        new AsmMovableData(parse(BITS32, source.replace("dd 3", "db 3")), symbols).addPasses(passes);
        new AsmMovableData(parse(BITS32, source.replace("dd 3", "dd bar")), symbols).addPasses(passes);
        assertTrue(passes.isEmpty());
        final var layout = new AsmMovableData(p, symbols);
        layout.addPasses(passes);
        assertEquals(3, passes.size());
        for (final var pass : passes) {
            final var next = pass.transform().apply(p);
            assertEquals(p.sections(), layout.canonical(next).sections());
            assertEquals(p.sections().getLast().section().flags(), next.sections().getLast().section().flags());
            assertEquals(4, next.sections().getLast().section().alignment());
        }
        assertTrue(AsmModuleCheck.restriction(parse(BITS32, source.replace("ret", "jmp eax"))).isPresent());
        assertTrue(AsmModuleCheck.restriction(parse(BITS32, source.replace("ret", "mov eax,foo\nret"))).isPresent());
    }

    @Test
    void ranksThousandsAndAccountsForLocalOrder() {
        final var random = new Random(37);
        final var data = new byte[256];
        final var scores = new ArrayList<Double>();
        for (int i = 0; i < 4096; i++) {
            random.nextBytes(data);
            scores.add(AsmCompressionModel.bits(data));
        }
        scores.sort(Double::compare);
        for (int i = 0; i < data.length; i++) data[i] = (byte) (i % 8);
        final var regular = AsmCompressionModel.bits(data);
        assertTrue(regular < scores.getFirst());
        for (int i = 0; i < data.length; i++) {
            final int index = random.nextInt(data.length);
            final byte value = data[index];
            data[index] = data[i];
            data[i] = value;
        }
        assertTrue(regular < AsmCompressionModel.bits(data));
        assertThrows(IllegalArgumentException.class, () -> AsmOptimizationGoal.COMPRESSED_SIZE.score(1, 1));
    }
}

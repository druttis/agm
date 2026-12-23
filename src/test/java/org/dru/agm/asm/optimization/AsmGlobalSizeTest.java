package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.source.*;
import org.dru.agm.asm.source.AsmNasmParser.FunctionRange;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;

import java.nio.file.Path;
import java.util.*;

import static org.dru.agm.asm.codegen.nasm.AsmNasmFormat.*;
import static org.dru.agm.asm.x86.AsmMode.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
class AsmGlobalSizeTest {
    private static AsmProgramNode parse(final AsmMode mode, final String text, final String... functions) {
        final var input = AsmPreprocessorVisitor.preprocess(AsmSourceFile.parse(Path.of("size.asm"), text));
        final var ranges = new ArrayList<FunctionRange>();
        for (int i = 0; i < functions.length; i++)
            ranges.add(new FunctionRange(functions[i], i + 1 < functions.length ? functions[i + 1] : null));
        return AsmNasmParser.parse(input, new AsmTarget(mode, Set.of(AsmFeature.SSE2)), ranges).program();
    }

    private static AsmGlobalSize run(final AsmProgramNode p, final AsmNasmFormat format, final int budget) {
        final var result = AsmOptimizer.optimizeSize(p, format, budget);
        System.out.println(result.summary());
        assertTrue(result.selected().bytes() <= result.original().bytes());
        return result;
    }

    @Test
    void shorterPrefixMakesBackwardJumpLonger() {
        final var p = parse(BITS32, "mov eax,eax\nagain: cmp eax,eax\nalign 128\njnz again\nret\n");
        final var result = run(p, WIN32, 1);
        assertSame(p, result.program());
        assertEquals(131, result.original().code());
        final var trial = result.trials().getFirst();
        assertEquals(135, trial.size().orElseThrow().code());
        assertEquals(AsmSymbolic.Result.EQUIVALENT, trial.verification().result());
    }

    @Test
    void instructionChoiceEnablesSharedHelper() {
        final var suffix = "add rax,rcx\n".repeat(6);
        final var p = parse(BITS64, "global one,two\none:\n" + suffix + "mov rbx,rbx\nret\ntwo:\n"
                + suffix + "ret\n", "one", "two");
        final var first = run(p, WIN64, 1);
        assertTrue(first.budgetReached());
        assertEquals(3, first.original().bytes() - first.selected().bytes(), first.trials().toString());
        final var best = run(p, WIN64, 8);
        assertTrue(best.selected().bytes() < first.selected().bytes(), best.trials().toString());
        assertTrue(AsmNasmWriterVisitor.generate(best.program(), WIN64).contains("agm_tail_"));
        assertEquals(best.trials(), run(p, WIN64, 8).trials());
        assertThrows(IllegalArgumentException.class, () -> AsmOptimizer.optimizeSize(p, WIN64, 0));
    }

    @Test
    void reorderWithMemoryAndData() {
        final var p = parse(BITS32, "jmp hot\ncold: mov eax,[ebx]\nret\nhot: mov eax,[ecx]\nret\n"
                + "section .data\ndb 1,2,3\nsection .bss\nresb 32\n");
        final var result = run(p, WIN32, 5);
        assertEquals(3, result.selected().data());
        assertTrue(result.selected().code() < result.original().code(), result.trials().toString());
    }

    @Test
    void functionOrderShortensJump() {
        final var p = parse(BITS64, "global main,filler,dest\nmain: jmp dest\nfiller:\n"
                + "nop\n".repeat(130) + "ret\ndest: ret\n", "main", "filler", "dest");
        final var result = run(p, WIN64, 1);
        assertTrue(result.path().contains("swap"), result.trials().toString());
        assertEquals(3, result.original().bytes() - result.selected().bytes());
    }

    @Test
    void flatBinaryCountsPadding() {
        final var p = parse(BITS16, "mov ax,ax\nret\nsection .data\ndb 1,2,3\n");
        final var result = run(p, BIN, 3);
        assertEquals(3, result.original().code());
        assertEquals(3, result.original().data());
        assertEquals(7, result.original().bytes());
    }

    @Test
    void directCallNeedsPrivateFrameContract() {
        final var p = parse(BITS64, "global main\nmain: call leaf\nret\nleaf: mov eax,7\nret\n", "main", "leaf");
        assertSame(p, run(p, WIN64, 4).program());
        final var result = AsmGlobalSize.search(p, WIN64, 5, Set.of(), Optional.of(AsmAbi.WIN64));
        System.out.println(result.summary());
        assertTrue(result.selected().bytes() < result.original().bytes(), result.trials().toString());
    }

    @Test
    void layoutAndUnsupportedInstructionsKeepOriginal() {
        final var p = parse(BITS64, "mov rax,rax\nmov rax,addr1\naddr1: ret\n");
        assertTrue(run(p, WIN64, 3).trials().isEmpty());
        final var simd = parse(BITS64, "mov rax,rax\npxor xmm0,xmm0\nret\n");
        final var result = run(simd, WIN64, 3);
        assertSame(simd, result.program());
        assertEquals(AsmSymbolic.Result.INCONCLUSIVE, result.trials().getFirst().verification().result());
    }
}

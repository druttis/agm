package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.source.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.verification.AsmFunctionVerifier.Contracts;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.*;

import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmRedundancyTest {
    private static final AsmFlow.Limits LIMITS = new AsmFlow.Limits(64, 32);

    private static AsmProgramNode parse(final String text) {
        final var file = AsmSourceFile.parse(Path.of("facts.asm"), text);
        return AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file),
                new AsmTarget(AsmMode.BITS64, Set.of())).program();
    }

    private static AsmProgramNode optimize(final AsmProgramNode p, final boolean stack) {
        return AsmRedundancyOptimizer.optimize(p, stack, Contracts.NONE);
    }

    private static void prove(final String code, final boolean stack, final int removed) {
        final var p = parse(code);
        final var result = optimize(p, stack);
        assertEquals(removed, AsmControlFlow.build(p).sites().size() - AsmControlFlow.build(result).sites().size(), code);
        assertSame(result, optimize(result, stack));
        final var proof = AsmVerification.check(p, result, LIMITS);
        assertEquals(AsmVerification.Verdict.PROVED, proof.verdict(), proof::summary);
        for (final long seed : List.of(17L, 234L)) {
            final var test = new AsmRegression("redundancy", seed, LIMITS, AsmEmulator.State.random(seed), p, result);
            assertTrue(test.replay().difference().isEmpty(), code);
        }
    }

    private static void retain(final String code) {
        final var p = parse(code);
        assertSame(p, optimize(p, true), code);
    }

    @Test
    void unsignedEdgesJoinAndLoop() {
        final var graph = AsmControlFlow.build(parse("""
                cmp al, 200
                ja high
                nop
                jmp done
                high: nop
                done: ret
                """));
        final var before = AsmPathFacts.analyze(graph).before();
        assertEquals(new AsmPathFacts.Range(0, 200), before.get(2).range(AL));
        assertEquals(new AsmPathFacts.Range(201, 255), before.get(4).range(AL));
        assertEquals(false, before.get(4).flags().get(Flag.CF));
        assertEquals(false, before.get(4).flags().get(Flag.ZF));
        assertEquals(new AsmPathFacts.Range(0, 255), before.get(5).range(AL));
        assertTrue(before.get(5).flags().isEmpty());
        final var sign = AsmPathFacts.analyze(AsmControlFlow.build(parse("test ax,ax\njs negative\nret\nnegative: ret")));
        assertEquals(false, sign.before().get(2).flags().get(Flag.SF));
        assertEquals(true, sign.before().get(3).flags().get(Flag.SF));
        final var impossible = AsmPathFacts.analyze(AsmControlFlow.build(parse("test ax,ax\njo overflow\nret\noverflow: ret")));
        assertFalse(impossible.before().containsKey(3));

        final var loop = AsmPathFacts.analyze(AsmControlFlow.build(parse("""
                mov eax, 1
                again: cmp eax, 7
                jae done
                inc eax
                jmp again
                done: ret
                """))).before();
        assertEquals(new AsmPathFacts.Range(0, 0xffff_ffffL), loop.get(1).range(EAX));
        assertEquals(new AsmPathFacts.Range(0, 6), loop.get(3).range(EAX));
        assertEquals(new AsmPathFacts.Range(7, 0xffff_ffffL), loop.get(5).range(EAX));
        assertEquals(false, loop.get(5).flags().get(Flag.CF));
    }

    @Test
    void branchFactsEliminateOnlyProvenWork() {
        prove("cmp rax, -1\njne done\nmov rax, -1\ndone: ret", false, 1);
        prove("test bx,bx\njnz done\nmov bx,0\ndone: ret", false, 1);
        prove("cmp al, 1\njae done\nmov al,0\ndone: ret", false, 1);
        prove("cmp ax,3\njb done\nmov dx,ax\ndone: cmp ax,3\nret", false, 1);
        prove("test eax,ecx\nmov ebx,edx\ntest eax,ecx\nret", false, 1);
        retain("cmp eax,1\njne done\nmov eax,1\ndone: ret");
        retain("cmp rax,1\nmov ah,2\njne done\nmov rax,1\ndone: ret");
        retain("cmp ax,1\ninc bx\njnz done\nmov ax,1\ndone: ret");
        retain("cmp ax,1\nje same\nsame: mov ax,1\nret");
        retain("cmp ax,1\nje same\nmov ax,2\nsame: mov ax,1\nret");
        retain("cmp ax,1\njnz done\nglobal other\nother: mov ax,1\ndone: ret");
        retain("cmp ax,1\nmov ah,3\ncmp ax,1\nret");
        retain("cmp ax,1\nstc\ncmp ax,1\nret");
        retain("test eax,ecx\nmov cl,1\ntest eax,ecx\nret");
        retain("cmp eax,[rbx]\ncmp eax,[rbx]\nret");
    }

    @Test
    void rejectedRewritesHaveReplayableCounterexamples() {
        for (final var code : List.of(
                "cmp eax,1\njne done\nmov eax,1\ndone: ret",
                "lea rax,[rbx+4]\ninc bl\nlea rax,[rbx+4]\nret",
                "cmp ax,3\ninc al\ncmp ax,3\nret",
                "mov eax,[rsp+8]\nmov byte [rsp+9],1\nmov eax,[rsp+8]\nret",
                "jz next\nmov eax,[rsp]\nnext:\nmov eax,[rsp]\nret")) {
            final var original = parse(code);
            assertSame(original, optimize(original, true));
            final var section = original.sections().getFirst();
            final var nodes = new ArrayList<>(section.children());
            int position = nodes.size() - 2; // Last instruction before RET, skipping its labels.
            while (nodes.get(position) instanceof AsmLabelNode) position--;
            nodes.remove(position);
            final var unsafe = original.withSections(List.of(section.withChildren(nodes)));
            final var check = AsmVerification.check(original, unsafe, LIMITS);
            assertEquals(AsmVerification.Verdict.COUNTEREXAMPLE, check.verdict(), code + " " + check.summary());
            final var regression = new AsmRegression("negative-control", 0, LIMITS,
                    check.counterexample().orElseThrow(), original, unsafe);
            assertTrue(regression.replay().difference().isPresent());
        }
    }

    @Test
    void addressesRequireAllInputsOnAllPaths() {
        final var lea = "lea rax,[rbx+rcx*4+8]\n";
        prove(lea + "jz next\nmov dl,3\nnext: " + lea + "ret", false, 1);
        for (final var write : List.of("mov bh,2", "mov cl,3", "mov eax,1", "call rdx"))
            retain(lea + "jz next\n" + write + "\nnext: " + lea + "ret");
        retain("lea rax,[rax+1]\nlea rax,[rax+1]\nret");
    }

    @Test
    void stackReuseAcrossBlocksAndWrites() {
        final var load = "mov eax,[rsp+8]\n";
        final var code = load + "jz next\nmov dword [rsp+12],1\nnext: " + load + "ret";
        assertSameUnprivileged(code);
        prove(code, true, 1);
        prove(load + "push rdx\nmov eax,[rsp+16]\npop rdx\nret", true, 1);
        for (final var write : List.of("mov byte [rsp+9],1", "mov word [rsp+7],0", "mov [rbx],ecx",
                "mov ah,1", "mov rsp,rdi", "push rcx", "call rbx"))
            retain(load + "jz next\n" + write + "\nnext: " + load + "ret");
        retain("mov rax,[rsp-8]\npush rdx\nmov rax,[rsp]\nret");
        retain("jz next\n" + load + "next: " + load + "ret");
        retain("mov eax,[rbx]\nmov eax,[rbx]\nret");
        final var p = parse(code);
        final var denied = new AsmEmulator.State(Collections.nCopies(16, 0L), Map.of(Flag.ZF, true),
                AsmMemoryImage.UNMAPPED, null);
        final var replay = new AsmRegression("first-fault", 0, LIMITS, denied, p, optimize(p, true)).replay();
        assertEquals(new AsmMemoryImage.Fault(8, false), replay.original().state().fault());
        assertTrue(replay.difference().isEmpty());
    }

    private static void assertSameUnprivileged(final String code) {
        final var p = parse(code);
        assertSame(p, optimize(p, false));
    }
}

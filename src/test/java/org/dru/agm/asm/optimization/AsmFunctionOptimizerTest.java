package org.dru.agm.asm.optimization;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.verification.*;
import static org.dru.agm.asm.verification.AsmFunctionVerifier.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import org.dru.agm.asm.analysis.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

class AsmFunctionOptimizerTest {
    private static final AsmSymbol MAIN = new AsmSymbol("start", AsmBinding.GLOBAL, AsmSymbolKind.FUNCTION);
    private static final AsmSymbol F = new AsmSymbol("worker", AsmBinding.LOCAL, AsmSymbolKind.FUNCTION);
    private static final AsmSymbol G = new AsmSymbol("other", AsmBinding.LOCAL, AsmSymbolKind.FUNCTION);
    private static final AsmInstructionNode END = op(RET);

    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static AsmInstructionNode call(final AsmSymbol fn) {
        return op(CALL, new AsmSymbolReference(fn));
    }

    private static AsmFunctionNode fn(final AsmSymbol symbol, final AsmNode... code) {
        return new AsmFunctionNode(symbol, new AsmBlockNode(List.of(code)));
    }

    private static AsmProgramNode program(final AsmFunctionNode... functions) {
        return new AsmProgramNode(new AsmTarget(AsmMode.BITS64, Set.of()),
                new AsmSymbolTable(Arrays.stream(functions).map(AsmFunctionNode::symbol).toList(),
                        List.of(new AsmExport(MAIN))),
                List.of(new AsmSectionNode(AsmSection.TEXT, List.of(functions))));
    }

    private static List<AsmInstructionNode> code(final AsmProgramNode p) {
        return AsmControlFlow.build(p).sites().stream().map(AsmControlFlow.Site::node).toList();
    }

    private static AsmProgramNode checked(final AsmProgramNode p, final Set<AsmSymbol> additional) {
        final var result = AsmOptimizer.optimizeFunctions(p, additional);
        assertNotSame(p, result);
        final var verifier = new AsmFunctionVerifier(p, AsmAbi.WIN64);
        final var inputs = new ArrayList<AsmEmulator.State>();
        for (int i = 0; i < 12; i++)
            inputs.add(AsmAbi.WIN64.enter(AsmEmulator.State.random(i), 0x10000));
        final var concrete = verifier.differential(result, additional, inputs, Contracts.NONE, 64, 256);
        final var symbolic = verifier.verifyRegisters(result, additional, 64);
        final var expected = new HashSet<>(additional);
        expected.add(MAIN);
        assertEquals(expected, concrete.keySet());
        assertEquals(expected, symbolic.keySet());
        expected.forEach(entry -> {
            assertEquals(Comparison.MATCH, concrete.get(entry));
            assertEquals(AsmSymbolic.Result.EQUIVALENT, symbolic.get(entry));
        });
        return result;
    }

    @Test
    void recursiveClobbersReachFixedPoint() {
        final var p = program(fn(MAIN, call(F), END), fn(F, call(G), END),
                fn(G, op(ADD, EAX, ECX), call(F), END));
        final var graph = AsmCallGraph.analyze(AsmControlFlow.build(p));
        assertEquals(Set.of(G), graph.transfers().get(F));
        assertTrue(graph.callClobbers(0).contains(EAX));
        assertTrue(graph.mayClobber(0, RAX));
        assertFalse(graph.callClobbers(0).contains(ECX));
    }

    @Test
    void indirectCallPinsAllFunctions() {
        final var p = program(fn(MAIN, op(CALL, RAX), END), fn(F, END));
        final var graph = AsmCallGraph.analyze(AsmControlFlow.build(p));
        assertEquals(Set.of(0), graph.unknownCalls());
        assertTrue(graph.callClobbers(0).contains(R15));
        assertSame(p, AsmOptimizer.optimizeFunctions(p, Set.of()));
    }

    @Test
    void inlineAndPruneUnreachableCycle() {
        final var add = op(ADD, EAX, ECX);
        final var p = program(fn(MAIN, call(F), END), fn(F, add, END), fn(G, call(G), END));
        final var result = checked(p, Set.of());
        assertEquals(List.of(add, END), code(result));
        assertEquals(Set.of(MAIN.name()), result.symbols().symbols().keySet());
        assertEquals(p.symbols().exports(), result.symbols().exports());
        assertSame(p, AsmOptimizer.optimizeFunctions(p, Set.of(F, G)));
    }

    @Test
    void specializeArgumentWithoutChangingPublicEntry() {
        for (final AsmOperand source : List.<AsmOperand>of(EDX, new AsmImmediate(42))) {
            final var kill = op(MOV, ECX, new AsmImmediate(0));
            final var p = program(fn(MAIN, op(MOV, ECX, source), call(F), kill, END),
                    fn(F, op(MOV, EAX, ECX), END));
            final var result = code(checked(p, Set.of()));
            assertEquals(3, result.size());
            assertEquals(List.of(EAX, source), result.getFirst().operands());
            assertSame(kill, result.get(1));
            assertSame(p, AsmOptimizer.optimizeFunctions(p, Set.of(F)));
        }
    }

    @Test
    void preserveLiveArgumentAndStackSensitiveCalls() {
        final var setup = op(MOV, ECX, EDX);
        final var p = program(fn(MAIN, setup, call(F), call(G), END),
                fn(F, op(MOV, EAX, ECX), END), fn(G, op(MOV, RAX, RSP), END));
        final var result = code(AsmOptimizer.optimizeFunctions(p, Set.of()));
        assertSame(setup, result.getFirst());
        assertEquals(CALL, result.get(2).opcode());
    }

    @Test
    void tailJumpToLongLeaf() {
        final var add = op(ADD, EAX, ECX);
        final var p = program(fn(MAIN, call(F), END), fn(F, add, add, add, add, END));
        final var result = code(checked(p, Set.of()));
        assertEquals(JMP, result.getFirst().opcode());
        assertSame(add, result.get(1));
    }

    @Test
    void jumpHasNoReturnSiteAndAddressTakenFunctionsRemainLive() {
        final var p = program(fn(MAIN, op(MOV, RAX, new AsmSymbolReference(G)),
                        op(MOV, ECX, EDX), op(JMP, new AsmSymbolReference(F)),
                        op(MOV, ECX, new AsmImmediate(0)), END),
                fn(F, op(MOV, EAX, ECX), END), fn(G, END));
        assertSame(p, AsmOptimizer.optimizeFunctions(p, Set.of()));
    }

    @Test
    void conflictingArgumentsPreventSpecialization() {
        final var kill = op(MOV, ECX, new AsmImmediate(0));
        final var p = program(fn(MAIN, op(MOV, ECX, EDX), call(F), kill,
                op(MOV, ECX, new AsmImmediate(42)), call(F), kill, END),
                fn(F, op(MOV, EAX, ECX), op(ADD, EAX, EAX), END));
        assertSame(p, AsmOptimizer.optimizeFunctions(p, Set.of()));
    }

    @Test
    void outlineEqualSuffixesOnce() {
        final var add = op(ADD, EAX, ECX);
        final var p = program(fn(MAIN, add, add, add, add, add, add, END),
                fn(F, add, add, add, add, add, add, END));
        final var result = checked(p, Set.of(F));
        assertEquals(3, result.symbols().symbols().size());
        assertEquals(9, code(result).size());
        assertEquals(code(result).getFirst().operands(), code(result).get(1).operands());
        assertSame(result, AsmOptimizer.optimizeFunctions(result, Set.of(F)));
    }
}

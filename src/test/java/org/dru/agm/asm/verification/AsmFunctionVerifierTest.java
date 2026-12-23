package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmAbi.*;
import static org.dru.agm.asm.verification.AsmFunctionVerifier.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmFunctionVerifierTest {
    private static final AsmSymbol MAIN = symbol("main", AsmBinding.GLOBAL);
    private static final AsmSymbol OTHER = symbol("other", AsmBinding.GLOBAL);
    private static final AsmSymbol F = symbol("f", AsmBinding.LOCAL);
    private static final AsmSymbol G = symbol("g", AsmBinding.LOCAL);
    private static final AsmSymbol EXT = symbol("ext", AsmBinding.EXTERN);
    private static final AsmInstructionNode END = op(RET);
    private static final long TOP = 0x10000;

    private static AsmSymbol symbol(final String name, final AsmBinding binding) {
        return new AsmSymbol(name, binding, AsmSymbolKind.FUNCTION);
    }

    private static AsmInstructionNode op(final AsmOpcode code, final AsmOperand... args) {
        return new AsmInstructionNode(code, args);
    }

    private static AsmInstructionNode call(final AsmSymbol symbol) {
        return op(CALL, new AsmSymbolReference(symbol));
    }

    private static AsmFunctionNode fn(final AsmSymbol symbol, final AsmNode... code) {
        return new AsmFunctionNode(symbol, new AsmBlockNode(List.of(code)));
    }

    private static AsmProgramNode program(final AsmAbi abi, final AsmFunctionNode... functions) {
        final var symbols = new ArrayList<AsmSymbol>();
        symbols.add(EXT);
        for (final var fn : functions)
            symbols.add(fn.symbol());
        return new AsmProgramNode(new AsmTarget(abi.convention().mode(), Set.of()),
                new AsmSymbolTable(symbols, List.of(new AsmExport(MAIN, "public_main"))),
                List.of(new AsmSectionNode(AsmSection.TEXT, List.of(functions))));
    }

    private static AsmEmulator.State input(final AsmAbi abi) {
        return abi.enter(AsmEmulator.State.random(19), TOP, 10, 20, 30, 40, 50);
    }

    @Test
    void reuseAcrossContractedCalls() {
        for (final var abi : AsmAbi.values()) {
            final var r = abi.result();
            final var sp = abi.stackPointer();
            final var space = new AsmImmediate(abi == WIN64 ? 40 : 4);
            final var load = op(MOV, r, new AsmMemory(r.size(), sp, abi.shadowBytes()));
            final var original = program(abi, fn(MAIN, op(SUB, sp, space), load, call(EXT), load, op(ADD, sp, space), END));
            final var empty = new AsmSequence(original.target(), List.of());
            final var contracts = new Contracts(Map.of(EXT, empty), Map.of());
            final var optimized = AsmOptimizer.optimize(original, true, contracts);
            assertNotSame(original, optimized);
            final var verifier = new AsmFunctionVerifier(original, abi);
            assertEquals(Comparison.MATCH, verifier.differential(optimized, Set.of(), List.of(input(abi)),
                    contracts, 20, 128).get(MAIN));
            assertSame(original, AsmOptimizer.optimize(original, true));
            assertSame(original, AsmOptimizer.optimize(original, false, contracts));
            for (final var change : List.of(op(INC, AL), op(MOV, new AsmMemory(r.size(), sp, abi.word()), r),
                    op(SUB, sp, space))) {
                final var unsafe = new Contracts(Map.of(EXT, new AsmSequence(original.target(), List.of(change))), Map.of());
                assertSame(original, AsmOptimizer.optimize(original, true, unsafe));
            }
            final var below = op(MOV, r, new AsmMemory(r.size(), sp, -abi.word()));
            final var alias = program(abi, fn(MAIN, below, call(EXT), below, END));
            assertSame(alias, AsmOptimizer.optimize(alias, true, contracts));
        }
    }

    @Test
    void nestedReturnsAndStackArguments() {
        for (final var abi : AsmAbi.values()) {
            final var r = abi.result();
            final var arg = new AsmMemory(r.size(), abi.stackPointer(), 3L * abi.word() + abi.shadowBytes());
            final var p = program(abi, fn(MAIN, call(F), END), fn(F, call(G), END),
                    fn(G, op(MOV, r, arg), END));
            final var verifier = new AsmFunctionVerifier(p, abi);
            final var result = verifier.run(MAIN, input(abi), Contracts.NONE, 6);
            assertEquals(Status.RETURNED, result.status());
            assertEquals(2, result.maxDepth());
            assertEquals(TOP - 3L * abi.word(), result.lowestSp());
            assertEquals(TOP, abi.sp(result.state()));
            assertEquals(abi == WIN64 ? 50L : 10L, result.state().registers().get(r.index()));
            assertEquals(Status.INCONCLUSIVE, verifier.run(MAIN, input(abi), Contracts.NONE, 5).status());
        }
    }

    @Test
    void rejectBrokenFramesAndNonvolatileWrites() {
        for (final var abi : AsmAbi.values()) {
            final var sp = abi.stackPointer();
            for (final var bad : List.of(op(INC, abi.preserved().getLast()), op(PUSH, abi.result()),
                    op(MOV, new AsmMemory(sp.size(), sp, 0), new AsmImmediate(0)))) {
                final var p = program(abi, fn(MAIN, call(F), END), fn(F, bad, END));
                final var verifier = new AsmFunctionVerifier(p, abi);
                assertEquals(Status.INVALID_ABI, verifier.run(MAIN, input(abi), Contracts.NONE, 10).status());
            }
            assertThrows(IllegalArgumentException.class, () -> abi.enter(input(abi), TOP + 1));
        }
    }

    @Test
    void explicitContractsForDirectAndIndirectCalls() {
        final var home = new AsmMemory(AsmOperandSize.QWORD, RSP, 8);
        for (final var call : List.of(call(EXT), op(CALL, RCX), op(CALL, new AsmMemory(AsmOperandSize.QWORD, RSP, 80)))) {
            final var p = program(WIN64, fn(MAIN, op(SUB, RSP, new AsmImmediate(40)), call,
                    op(ADD, RSP, new AsmImmediate(40)), END));
            final var verifier = new AsmFunctionVerifier(p, WIN64);
            final var summary = new AsmSequence(p.target(), List.of(op(MOV, home, RDX), op(MOV, RAX, home)));
            final var contracts = new Contracts(Map.of(EXT, summary), Map.of(10L, summary, 50L, summary));
            final var state = input(WIN64);
            assertEquals(Status.INCONCLUSIVE, verifier.run(MAIN, state, Contracts.NONE, 8).status());
            final var result = verifier.run(MAIN, state, contracts, 8);
            assertEquals(Status.RETURNED, result.status());
            assertEquals(20L, result.state().registers().get(RAX.index()));
            assertEquals(AsmSymbolic.Result.INCONCLUSIVE, verifier.verifyRegisters(p, Set.of(), 8).get(MAIN));
        }
    }

    @Test
    void narrowIndirectTargetsAreOutsideCdecl() {
        final var p = program(WIN32_CDECL, fn(MAIN, op(MOV, EAX, new AsmImmediate(10)), op(CALL, AX), END));
        final var summary = new AsmSequence(p.target(), List.of());
        final var contracts = new Contracts(Map.of(), Map.of(10L, summary));
        assertEquals(Status.INCONCLUSIVE, new AsmFunctionVerifier(p, WIN32_CDECL)
                .run(MAIN, input(WIN32_CDECL), contracts, 8).status());
    }

    @Test
    void conditionalCallsAndRecursionRespectStepLimit() {
        final var done = new AsmSymbol("done", AsmBinding.LOCAL);
        final var fn = fn(MAIN, op(TEST, RCX, RCX), op(JZ, new AsmSymbolReference(done)),
                op(DEC, RCX), call(MAIN), new AsmLabelNode(done), END);
        final var base = program(WIN64, fn);
        final var p = new AsmProgramNode(base.target(), new AsmSymbolTable(List.of(MAIN, done), List.of()),
                base.sections());
        final var verifier = new AsmFunctionVerifier(p, WIN64);
        final var state = WIN64.enter(AsmEmulator.State.random(1), TOP, 3);
        assertEquals(Status.INCONCLUSIVE, verifier.run(MAIN, state, Contracts.NONE, 17).status());
        final var result = verifier.run(MAIN, state, Contracts.NONE, 18);
        assertEquals(Status.RETURNED, result.status());
        assertEquals(3, result.maxDepth());
    }

    @Test
    void externalCallRequiresShadowSpaceAndAlignment() {
        for (final int bytes : List.of(8, 32)) {
            final var p = program(WIN64, fn(MAIN, op(SUB, RSP, new AsmImmediate(bytes)), call(EXT),
                    op(ADD, RSP, new AsmImmediate(bytes)), END));
            final var contracts = new Contracts(Map.of(EXT, new AsmSequence(p.target(), List.of())), Map.of());
            assertEquals(Status.INVALID_ABI, new AsmFunctionVerifier(p, WIN64)
                    .run(MAIN, input(WIN64), contracts, 8).status());
        }
    }

    @Test
    void compareAllEntriesAfterPruningAndDetectMissingEntry() {
        for (final var abi : AsmAbi.values()) {
            final var p = program(abi, fn(MAIN, call(F), END), fn(OTHER, op(INC, abi.result()), END),
                    fn(F, op(ADD, abi.result(), new AsmImmediate(7)), END), fn(G, END));
            final var optimized = AsmOptimizer.optimizeFunctions(p, Set.of());
            assertFalse(optimized.symbols().symbols().containsKey(G.name()));
            final var verifier = new AsmFunctionVerifier(p, abi);
            final var inputs = List.of(input(abi), abi.enter(AsmEmulator.State.random(23), TOP));
            assertEquals(Map.of(MAIN, Comparison.MATCH, OTHER, Comparison.MATCH),
                    verifier.differential(optimized, Set.of(), inputs, Contracts.NONE, 16, 64));
            assertEquals(Map.of(MAIN, AsmSymbolic.Result.EQUIVALENT, OTHER, AsmSymbolic.Result.EQUIVALENT),
                    verifier.verifyRegisters(optimized, Set.of(), 16));
            final var wrong = program(abi, fn(MAIN, END));
            assertEquals(Map.of(MAIN, Comparison.DIFFERENT, OTHER, Comparison.DIFFERENT),
                    verifier.differential(wrong, Set.of(), inputs, Contracts.NONE, 16, 64));
            assertEquals(AsmSymbolic.Result.DIFFERENT, verifier.verifyRegisters(wrong, Set.of(), 16).get(MAIN));
        }
    }

    @Test
    void observeCallerMemoryButIgnoreVolatilesAndShadowSpace() {
        final var p = program(WIN64, fn(MAIN, END));
        final var verifier = new AsmFunctionVerifier(p, WIN64);
        for (final int offset : List.of(8, 40)) {
            final var dst = new AsmMemory(AsmOperandSize.QWORD, RSP, offset);
            final var changed = program(WIN64, fn(MAIN, op(INC, R11), op(MOV, dst, RCX), END));
            assertEquals(offset == 8 ? Comparison.MATCH : Comparison.DIFFERENT,
                    verifier.differential(changed, Set.of(), List.of(input(WIN64)), Contracts.NONE, 8, 0).get(MAIN));
        }
    }
}

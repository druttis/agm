package org.dru.agm.asm.verification;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.AsmRegister;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.PUSH;

/** Concrete calls use instruction indices as return tokens, with -1 for the outer caller. */
public final class AsmFunctionVerifier {
    public record Contracts(Map<AsmSymbol, AsmSequence> external, Map<Long, AsmSequence> indirect) {
        public static final Contracts NONE = new Contracts(Map.of(), Map.of());

        public Contracts {
            external = Map.copyOf(external);
            indirect = Map.copyOf(indirect);
        }
    }

    public enum Status { RETURNED, INVALID_ABI, FAULT, INCONCLUSIVE }
    public record Execution(Status status, AsmEmulator.State state, int maxDepth, long lowestSp) {}
    public enum Comparison { MATCH, DIFFERENT, INVALID_ABI, INCONCLUSIVE }
    private record Frame(long sp, long address) {}

    private final AsmControlFlow graph;
    private final AsmAbi abi;
    private final Set<AsmSymbol> functions;

    public AsmFunctionVerifier(final AsmProgramNode program, final AsmAbi abi) {
        if (program.target().mode() != abi.convention().mode())
            throw new IllegalArgumentException("ABI and target mode differ");
        this.abi = abi;
        graph = AsmControlFlow.build(program);
        functions = AsmCallGraph.analyze(graph).transfers().keySet();
    }

    private AsmSequence contract(final AsmOperand operand, final AsmEmulator.State state,
                                 final Contracts contracts) {
        return switch (operand) {
            case AsmSymbolReference ref -> ref.symbol().binding() == AsmBinding.EXTERN
                    ? contracts.external.get(ref.symbol()) : null;
            case AsmRegister r -> r.size().bytes() == abi.word()
                    ? contracts.indirect.get(state.registers().get(r.index())) : null;
            case AsmMemory m -> m.size().bytes() == abi.word() && m.symbol() == null && m.base() != AsmRegister.RIP
                    ? contracts.indirect.get(state.memory().load(
                            AsmEmulator.address(m, graph.program().target().mode(), state.registers()), abi.word()))
                    : null;
            default -> null;
        };
    }

    private AsmEmulator.State popReturn(final AsmEmulator.State state, final Frame frame) {
        if (abi.sp(state) != frame.sp || state.memory().load(frame.sp, abi.word()) != frame.address)
            return null;
        final var regs = new ArrayList<>(state.registers());
        regs.set(abi.stackPointer().index(), abi.narrow(frame.sp + abi.word()));
        return new AsmEmulator.State(regs, state.flags(), state.memory(), null);
    }

    public Execution run(final AsmSymbol entry, final AsmEmulator.State input, final Contracts contracts,
                         final int steps) {
        Objects.requireNonNull(contracts);
        if (steps < 0 || !functions.contains(entry) || input.fault() != null)
            throw new IllegalArgumentException("Invalid function entry, input or step limit");
        var state = AsmEmulator.run(new AsmSequence(graph.program().target(), List.of()), input);
        long low = abi.sp(state);
        if ((low + abi.word()) % abi.alignment() != 0)
            return new Execution(Status.INVALID_ABI, state, 0, low);
        final var frames = new ArrayDeque<Frame>();
        frames.push(new Frame(low, abi.narrow(-1)));
        int depth = 0;
        Integer pc = graph.labels().get(entry);
        try {
            for (int i = 0; i < steps && pc != null && !graph.layoutSensitive(); i++) {
                final var site = graph.sites().get(pc);
                final var n = site.node();
                final var args = n.operands();
                final var target = graph.program().target();
                switch (site.effects().flow()) {
                    case NEXT -> {
                        final AsmSequence operation;
                        try {
                            operation = new AsmSequence(target, List.of(n));
                        } catch (final IllegalArgumentException unsupported) {
                            return new Execution(Status.INCONCLUSIVE, state, depth, low);
                        }
                        state = AsmEmulator.run(operation, state);
                        if (Long.compareUnsigned(abi.sp(state), low) < 0)
                            low = abi.sp(state);
                        pc = site.successors().isEmpty() ? null : pc + 1;
                    }
                    case BRANCH -> {
                        if (!state.flags().keySet().containsAll(site.effects().flagsRead()))
                            return new Execution(Status.INCONCLUSIVE, state, depth, low);
                        if (AsmFlow.condition(n.opcode(), state.flags(), a -> !a, (a, b) -> a || b, (a, b) -> a ^ b))
                            pc = site.target();
                        else
                            pc = site.successors().contains(pc + 1) ? pc + 1 : null;
                    }
                    case JUMP -> pc = site.target();
                    case CALL -> {
                        if (site.successors().isEmpty())
                            return new Execution(Status.INCONCLUSIVE, state, depth, low);
                        final var summary = site.target() == null ? contract(args.getFirst(), state, contracts) : null;
                        if (site.target() == null && (summary == null || !summary.target().equals(target)))
                            return new Execution(Status.INCONCLUSIVE, state, depth, low);
                        final long sp = abi.sp(state);
                        if (summary != null && (sp % abi.alignment() != 0
                                || Long.compareUnsigned(frames.peek().sp - sp, abi.shadowBytes()) < 0
                                || Long.compareUnsigned(sp, frames.peek().sp) > 0))
                            return new Execution(Status.INVALID_ABI, state, depth, low);
                        final int continuation = pc + 1;
                        final var push = new AsmInstructionNode(PUSH, new AsmImmediate(continuation));
                        state = AsmEmulator.run(new AsmSequence(target, List.of(push)), state);
                        if (state.fault() != null)
                            return new Execution(Status.FAULT, state, depth, low);
                        final var frame = new Frame(abi.sp(state), continuation);
                        if (Long.compareUnsigned(frame.sp, low) < 0)
                            low = frame.sp;
                        depth = Math.max(depth, frames.size());
                        if (summary == null) {
                            frames.push(frame);
                            pc = site.target();
                        } else {
                            final var called = AsmEmulator.run(summary, state);
                            if (called.fault() != null)
                                return new Execution(Status.FAULT, called, depth, low);
                            final var returned = popReturn(called, frame);
                            if (returned == null || !abi.saved(state, called))
                                return new Execution(Status.INVALID_ABI, called, depth, low);
                            state = returned;
                            pc = continuation;
                        }
                    }
                    case RETURN -> {
                        if (!args.isEmpty())
                            return new Execution(Status.INVALID_ABI, state, depth, low);
                        final var frame = frames.pop();
                        final var returned = popReturn(state, frame);
                        if (returned == null)
                            return new Execution(Status.INVALID_ABI, state, depth, low);
                        state = returned;
                        if (frames.isEmpty())
                            return new Execution(abi.saved(input, state) ? Status.RETURNED : Status.INVALID_ABI,
                                    state, depth, low);
                        pc = (int) frame.address;
                    }
                }
                if (state.fault() != null)
                    return new Execution(Status.FAULT, state, depth, low);
            }
        } catch (final AsmMemoryImage.Denied denied) {
            state = new AsmEmulator.State(state.registers(), state.flags(), state.memory(), denied.fault);
            return new Execution(Status.FAULT, state, depth, low);
        }
        return new Execution(Status.INCONCLUSIVE, state, depth, low);
    }

    private Set<AsmSymbol> entries(final Set<AsmSymbol> additional) {
        final var entries = new LinkedHashSet<>(additional);
        functions.stream().filter(f -> f.binding() == AsmBinding.GLOBAL).forEach(entries::add);
        if (entries.isEmpty() || !functions.containsAll(entries))
            throw new IllegalArgumentException("Expected defined entry functions");
        return entries;
    }

    private boolean retained(final AsmFunctionVerifier candidate, final AsmSymbol entry) {
        return candidate.functions.contains(entry) && graph.program().symbols().exports().values().stream()
                .filter(e -> e.symbol().equals(entry))
                .allMatch(e -> e.equals(candidate.graph.program().symbols().exports().get(e.exportedName())));
    }

    private Comparison compare(final AsmEmulator.State input, final Execution a, final Execution b,
                               final int privateBytes) {
        if (a.status == Status.INCONCLUSIVE || b.status == Status.INCONCLUSIVE)
            return Comparison.INCONCLUSIVE;
        if (a.status == Status.INVALID_ABI || b.status == Status.INVALID_ABI)
            return Comparison.INVALID_ABI;
        if (a.status != b.status || !Objects.equals(a.state.fault(), b.state.fault()))
            return Comparison.DIFFERENT;
        if (a.status == Status.FAULT)
            return Comparison.INCONCLUSIVE;
        final int index = abi.result().index();
        if (!a.state.registers().get(index).equals(b.state.registers().get(index)))
            return Comparison.DIFFERENT;
        final var x = a.state.memory();
        final var y = b.state.memory();
        final var addresses = new HashSet<>(x.cells().keySet());
        addresses.addAll(y.cells().keySet());
        final long sp = abi.sp(input);
        final long caller = sp + abi.word();
        for (final long address : addresses) {
            if (Long.compareUnsigned(address - (sp - privateBytes), privateBytes) < 0
                    || Long.compareUnsigned(address - caller, abi.shadowBytes()) < 0)
                continue;
            if (!x.at(address).equals(y.at(address)))
                return Comparison.DIFFERENT;
        }
        return Comparison.MATCH;
    }

    /** MATCH refers only to the supplied concrete inputs. */
    public Map<AsmSymbol, Comparison> differential(final AsmProgramNode replacement,
            final Set<AsmSymbol> additional, final List<AsmEmulator.State> inputs,
            final Contracts contracts, final int steps, final int privateBytes) {
        final var candidate = new AsmFunctionVerifier(replacement, abi);
        if (!graph.program().target().equals(replacement.target()) || inputs.isEmpty() || steps < 0
                || privateBytes < 0 || privateBytes > 65535)
            throw new IllegalArgumentException("Invalid differential test configuration");
        for (final var input : inputs)
            if (Long.compareUnsigned(abi.sp(input), privateBytes) < 0)
                throw new IllegalArgumentException("Private stack wraps");
        final var results = new LinkedHashMap<AsmSymbol, Comparison>();
        for (final var entry : entries(additional)) {
            var result = retained(candidate, entry) ? Comparison.MATCH : Comparison.DIFFERENT;
            for (final var input : inputs) {
                if (result == Comparison.DIFFERENT || result == Comparison.INVALID_ABI)
                    break;
                final var a = run(entry, input, contracts, steps);
                final var b = candidate.run(entry, input, contracts, steps);
                final var current = compare(input, a, b, privateBytes);
                if (current != Comparison.MATCH)
                    result = current;
            }
            results.put(entry, result);
        }
        return Map.copyOf(results);
    }

    // Private call frames can be erased only when the code cannot observe them.
    private AsmSequence registerTrace(final AsmSymbol entry, final int steps) {
        final var code = new ArrayList<AsmInstructionNode>();
        final var returns = new ArrayDeque<Integer>();
        Integer pc = graph.labels().get(entry);
        for (int i = 0; i < steps && pc != null && !graph.layoutSensitive(); i++) {
            final var site = graph.sites().get(pc);
            final var node = site.node();
            switch (site.effects().flow()) {
                case CALL -> {
                    if (site.successors().isEmpty())
                        return null;
                    returns.push(pc + 1);
                    pc = site.target();
                }
                case JUMP -> pc = site.target();
                case RETURN -> {
                    if (!node.operands().isEmpty())
                        return null;
                    if (returns.isEmpty()) {
                        try {
                            return new AsmSequence(graph.program().target(), code);
                        } catch (final IllegalArgumentException unsupported) {
                            return null;
                        }
                    }
                    pc = returns.pop();
                }
                case NEXT -> {
                    if (site.effects().readsMemory() || site.effects().writesMemory()
                            || node.operands().stream().anyMatch(a -> a instanceof AsmMemory
                            || a instanceof AsmRegister r && r.overlaps(abi.stackPointer())))
                        return null;
                    code.add(node);
                    pc = site.successors().isEmpty() ? null : pc + 1;
                }
                default -> { return null; }
            }
        }
        return null;
    }

    public Map<AsmSymbol, AsmSymbolic.Result> verifyRegisters(final AsmProgramNode replacement,
            final Set<AsmSymbol> additional, final int steps) {
        if (!graph.program().target().equals(replacement.target()) || steps < 0)
            throw new IllegalArgumentException("Invalid verification configuration");
        final var candidate = new AsmFunctionVerifier(replacement, abi);
        final var results = new LinkedHashMap<AsmSymbol, AsmSymbolic.Result>();
        for (final var entry : entries(additional)) {
            if (!retained(candidate, entry)) {
                results.put(entry, AsmSymbolic.Result.DIFFERENT);
                continue;
            }
            final var a = registerTrace(entry, steps);
            final var b = candidate.registerTrace(entry, steps);
            results.put(entry, a == null || b == null ? AsmSymbolic.Result.INCONCLUSIVE
                    : AsmSymbolic.verifyRegisters(a, b, abi));
        }
        return Map.copyOf(results);
    }
}

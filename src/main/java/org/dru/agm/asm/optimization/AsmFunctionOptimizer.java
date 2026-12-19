package org.dru.agm.asm.optimization;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Closed, flat functions with explicit exits and private, unobservable call frames. */
public final class AsmFunctionOptimizer extends AsmRewriterVisitor<Void> {
    private final Map<AsmSymbol, List<AsmInstructionNode>> bodies = new LinkedHashMap<>();
    private final Set<AsmSymbol> roots = new HashSet<>();
    private final AsmProgramNode program;
    private final AsmCallGraph graph;
    private final List<AsmFunctionNode> helpers = new ArrayList<>();
    private final Set<AsmSymbol> removed = new HashSet<>();

    private AsmFunctionOptimizer(final AsmProgramNode program, final AsmCallGraph graph) {
        this.program = program;
        this.graph = graph;
    }

    public static AsmProgramNode optimize(final AsmProgramNode program, final Set<AsmSymbol> entries) {
        final var flow = AsmControlFlow.build(program);
        final var graph = AsmCallGraph.analyze(flow);
        if (!graph.transfers().keySet().containsAll(entries))
            throw new IllegalArgumentException("Expected defined entry functions");
        final var pass = new AsmFunctionOptimizer(program, graph);
        if (flow.layoutSensitive() || !graph.unknownCalls().isEmpty() || !pass.collect(entries))
            return program;
        pass.prune();
        pass.specialize();
        pass.inlineAndTail();
        pass.outline();
        final var result = pass.visitProgramNode(program, null);
        AsmValidationVisitor.validate(result);
        return result;
    }

    private static AsmSymbol target(final AsmInstructionNode n) {
        return (n.opcode() == CALL || n.opcode() == JMP)
                && n.operands().getFirst() instanceof AsmSymbolReference ref ? ref.symbol() : null;
    }

    private boolean collect(final Set<AsmSymbol> entries) {
        roots.addAll(entries);
        program.symbols().exports().values().forEach(e -> roots.add(e.symbol()));
        for (final var section : program.sections()) {
            if (!section.section().flags().contains(AsmSectionFlag.EXECUTE))
                continue;
            for (final var child : section.children()) {
                if (!(child instanceof AsmFunctionNode fn))
                    return false;
                if (fn.symbol().binding() == AsmBinding.GLOBAL)
                    roots.add(fn.symbol());
                final var body = new ArrayList<AsmInstructionNode>();
                for (final var item : fn.body().children()) {
                    if (!(item instanceof AsmInstructionNode n))
                        return false;
                    if (n.opcode() == JMP && (target(n) == null || !graph.transfers().containsKey(target(n))))
                        return false;
                    for (final var arg : n.operands()) {
                        if (arg instanceof AsmMemory m && m.symbol() != null)
                            roots.add(m.symbol());
                        if (arg instanceof AsmSymbolReference ref && target(n) == null)
                            roots.add(ref.symbol());
                    }
                    body.add(n);
                }
                if (body.isEmpty() || body.getLast().opcode() != RET && body.getLast().opcode() != JMP)
                    return false;
                bodies.put(fn.symbol(), body);
            }
        }
        return roots.stream().anyMatch(bodies::containsKey);
    }

    private void prune() {
        final var pending = new ArrayDeque<>(roots);
        final var live = new HashSet<AsmSymbol>();
        while (!pending.isEmpty()) {
            final var fn = pending.pop();
            if (live.add(fn))
                pending.addAll(graph.transfers().getOrDefault(fn, Set.of()));
        }
        removed.addAll(bodies.keySet());
        removed.removeAll(live);
        bodies.keySet().removeAll(removed);
    }

    private static boolean simple(final AsmInstructionNode n) {
        return switch (n.opcode()) {
            case MOV, ADD, SUB, AND, OR, XOR, CMP, TEST -> n.operands().stream().allMatch(a ->
                    a instanceof AsmImmediate || a instanceof AsmRegister r
                            && r.family() == AsmRegisterFamily.GPR && !r.overlaps(AsmRegister.SP));
            default -> false;
        };
    }

    private static boolean leaf(final List<AsmInstructionNode> body) {
        return body != null && body.getLast().opcode() == RET && body.getLast().operands().isEmpty()
                && body.subList(0, body.size() - 1).stream().allMatch(AsmFunctionOptimizer::simple);
    }

    private record Site(List<AsmInstructionNode> body, int index) {}

    private List<Site> references(final AsmSymbol fn) {
        final var sites = new ArrayList<Site>();
        for (final var body : bodies.values())
            for (int i = body.size() - 1; i >= 0; i--)
                if (fn.equals(target(body.get(i))))
                    sites.add(new Site(body, i));
        return sites;
    }

    // Forward a common argument directly into the first use. Require a full kill
    // after every call, so the former argument register cannot carry a result.
    private void specialize() {
        for (final var entry : bodies.entrySet()) {
            final var body = entry.getValue();
            if (roots.contains(entry.getKey()) || !leaf(body) || body.size() < 2)
                continue;
            final var first = body.getFirst();
            if (!(first.operands().getLast() instanceof AsmRegister arg)
                    || !(first.operands().getFirst() instanceof AsmRegister dst) || dst.overlaps(arg)
                    || body.subList(1, body.size() - 1).stream().flatMap(n -> n.operands().stream())
                    .anyMatch(a -> a instanceof AsmRegister r && r.overlaps(arg)))
                continue;
            final var sites = references(entry.getKey());
            if (sites.isEmpty())
                continue;
            final var source = argument(sites.getFirst(), arg);
            if (source == null || sites.stream().anyMatch(s -> !source.equals(argument(s, arg))))
                continue;
            final var replacement = first.withOperands(List.of(dst, source));
            try {
                AsmInstructions.resolve(replacement, program.target());
            } catch (IllegalArgumentException unsupported) {
                continue;
            }
            body.set(0, replacement);
            for (final var site : sites)
                site.body.remove(site.index - 1);
        }
    }

    private static AsmOperand argument(final Site site, final AsmRegister arg) {
        if (site.body.get(site.index).opcode() != CALL || site.index == 0 || site.index + 1 >= site.body.size())
            return null;
        final var before = site.body.get(site.index - 1);
        final var after = site.body.get(site.index + 1);
        if (site.index + 2 < site.body.size() && site.body.get(site.index + 2).opcode() == CALL)
            return null;
        if (before.opcode() != MOV || !simple(before) || before.operands().getFirst() != arg
                || after.opcode() != MOV || after.operands().getFirst() != arg
                || !(after.operands().getLast() instanceof AsmImmediate))
            return null;
        return before.operands().getLast();
    }

    private void inlineAndTail() {
        for (final var fn : List.copyOf(bodies.keySet())) {
            final var body = bodies.get(fn);
            if (roots.contains(fn) || !leaf(body))
                continue;
            final var sites = references(fn);
            final boolean inline = body.size() <= 4 && (sites.size() == 1 || body.size() <= 2)
                    && sites.stream().allMatch(s -> s.body.get(s.index).opcode() == CALL);
            if (inline) {
                for (final var site : sites) {
                    site.body.remove(site.index);
                    site.body.addAll(site.index, body.subList(0, body.size() - 1));
                }
                bodies.remove(fn);
                removed.add(fn);
            } else {
                for (final var site : sites) {
                    final var caller = site.body;
                    if (site.index == caller.size() - 2 && caller.getLast().opcode() == RET
                            && caller.getLast().operands().isEmpty()) {
                        caller.removeLast();
                        caller.set(site.index, new AsmInstructionNode(JMP, new AsmSymbolReference(fn)));
                    }
                }
            }
        }
    }

    private record Step(AsmOpcode opcode, List<AsmOperand> operands) {}

    // Share long equal suffixes via a tail jump. Six two-byte operations plus
    // RET already pay for two near jumps, even with only two occurrences.
    private void outline() {
        final var groups = new LinkedHashMap<List<Step>, List<List<AsmInstructionNode>>>();
        for (final var body : bodies.values()) {
            if (body.size() < 7 || body.getLast().opcode() != RET || !body.getLast().operands().isEmpty())
                continue;
            final var suffix = body.subList(body.size() - 7, body.size());
            if (suffix.stream().limit(6).allMatch(AsmFunctionOptimizer::simple)) {
                final var key = suffix.stream().map(n -> new Step(n.opcode(), n.operands())).toList();
                groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(suffix);
            }
        }
        int id = 0;
        for (final var group : groups.values()) {
            if (group.size() < 2)
                continue;
            String name;
            do {
                name = "agm_tail_" + id++;
            } while (program.symbols().symbols().containsKey(name));
            final var symbol = new AsmSymbol(name, AsmBinding.LOCAL, AsmSymbolKind.FUNCTION);
            helpers.add(new AsmFunctionNode(symbol, new AsmBlockNode(group.getFirst())));
            for (final var suffix : group) {
                suffix.clear();
                suffix.add(new AsmInstructionNode(JMP, new AsmSymbolReference(symbol)));
            }
        }
    }

    @Override
    public AsmProgramNode visitProgramNode(final AsmProgramNode node, final Void context) {
        final var result = super.visitProgramNode(node, context);
        if (removed.isEmpty() && helpers.isEmpty())
            return result;
        final var symbols = new ArrayList<>(node.symbols().symbols().values());
        symbols.removeAll(removed);
        helpers.forEach(fn -> symbols.add(fn.symbol()));
        final var table = new AsmSymbolTable(symbols, List.copyOf(node.symbols().exports().values()), node.symbols().constants());
        return new AsmProgramNode(node.target(), table, result.sections());
    }

    @Override
    public AsmSectionNode visitSectionNode(final AsmSectionNode node, final Void context) {
        if (!node.section().flags().contains(AsmSectionFlag.EXECUTE))
            return node;
        final var children = new ArrayList<AsmNode>();
        for (final var child : node.children()) {
            final var fn = (AsmFunctionNode) child;
            if (!removed.contains(fn.symbol()))
                children.add(fn.withBody(fn.body().withChildren(bodies.get(fn.symbol()))));
        }
        if (node == program.sections().stream()
                .filter(s -> s.section().flags().contains(AsmSectionFlag.EXECUTE)).findFirst().orElseThrow())
            children.addAll(helpers);
        return node.withChildren(children);
    }
}

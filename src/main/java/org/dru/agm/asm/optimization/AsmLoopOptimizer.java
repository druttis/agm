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

/** Bounded transformations of single-entry, register-only countdown loops. */
public final class AsmLoopOptimizer extends AsmRewriterVisitor<Void> {
    private final AsmControlFlow graph;
    private final Map<Integer, List<AsmInduction>> updates = new HashMap<>();
    private final Map<AsmSymbol, Integer> references = new HashMap<>();
    private final Set<AsmSymbol> removed = new HashSet<>();
    private final List<AsmSymbol> added = new ArrayList<>();
    private int serial;

    private AsmLoopOptimizer(final AsmControlFlow graph) {
        this.graph = graph;
        for (final var induction : AsmInduction.analyze(graph))
            updates.computeIfAbsent(induction.header(), ignored -> new ArrayList<>()).add(induction);
        for (final var site : graph.sites())
            for (final var operand : site.node().operands()) {
                if (operand instanceof AsmSymbolReference ref)
                    references.merge(ref.symbol(), 1, Integer::sum);
                if (operand instanceof AsmMemory m && m.symbol() != null)
                    references.merge(m.symbol(), 1, Integer::sum);
            }
    }

    public static AsmProgramNode optimize(final AsmProgramNode program) {
        final var graph = AsmControlFlow.build(program);
        if (graph.layoutSensitive())
            return program;
        final var pass = new AsmLoopOptimizer(graph);
        var result = pass.visitProgramNode(program, null);
        if (!pass.removed.isEmpty() || !pass.added.isEmpty()) {
            final var symbols = new ArrayList<>(program.symbols().symbols().values());
            symbols.removeAll(pass.removed);
            symbols.addAll(pass.added);
            result = new AsmProgramNode(program.target(), new AsmSymbolTable(symbols,
                    List.copyOf(program.symbols().exports().values()), program.symbols().constants()), result.sections());
        }
        AsmValidationVisitor.validate(result);
        return result;
    }

    @Override
    public AsmNode visitBlockNode(final AsmBlockNode node, final Void context) {
        final var block = (AsmBlockNode) super.visitBlockNode(node, context);
        return block.withChildren(transform(block.children()));
    }

    @Override
    public AsmNode visitSectionNode(final AsmSectionNode node, final Void context) {
        final var section = (AsmSectionNode) super.visitSectionNode(node, context);
        return section.withChildren(transform(section.children()));
    }

    private record Loop(AsmInstructionNode init, AsmLabelNode label, AsmRegister counter, long count,
                        List<AsmNode> body, AsmInstructionNode step, AsmInstructionNode branch, int end) {}

    private boolean privateLabel(final AsmLabelNode label) {
        final var symbol = label.symbol();
        return symbol.binding() == AsmBinding.LOCAL && symbol.kind() == AsmSymbolKind.LABEL
                && references.getOrDefault(symbol, 0) == 1;
    }

    private static boolean jumpsTo(final AsmInstructionNode jump, final AsmLabelNode label) {
        return jump.operands().equals(List.of(new AsmSymbolReference(label.symbol())));
    }

    private Loop match(final List<AsmNode> nodes, final int start) {
        if (start + 3 >= nodes.size() || !(nodes.get(start) instanceof AsmInstructionNode init)
                || init.opcode() != MOV || !(init.operands().getFirst() instanceof AsmRegister counter)
                || counter.overlaps(AsmRegister.SP) || !(init.operands().getLast() instanceof AsmImmediate k)
                || k.value() <= 0 || !(nodes.get(start + 1) instanceof AsmLabelNode label) || !privateLabel(label))
            return null;
        final var header = graph.labels().get(label.symbol());
        if (header == null)
            return null;
        for (final var update : updates.getOrDefault(header, List.of())) {
            if (update.register() != counter || update.step() != -1)
                continue;
            final var step = graph.sites().get(update.update()).node();
            if (step.opcode() != DEC && step.opcode() != SUB)
                continue;
            for (int j = start + 2; j + 1 < nodes.size() && j <= start + 34; j++) {
                if (nodes.get(j) == step && nodes.get(j + 1) instanceof AsmInstructionNode branch
                        && (branch.opcode() == JNZ || branch.opcode() == JNE) && jumpsTo(branch, label))
                    return new Loop(init, label, counter, k.value(), nodes.subList(start + 2, j), step, branch, j + 2);
            }
        }
        return null;
    }

    private static boolean simple(final AsmNode node) {
        if (!(node instanceof AsmInstructionNode n))
            return false;
        return switch (n.opcode()) {
            case MOV, ADD, SUB, AND, OR, XOR, INC, DEC, IMUL, NEG, NOT ->
                    n.operands().stream().allMatch(a -> a instanceof AsmImmediate
                            || a instanceof AsmRegister r && !r.overlaps(AsmRegister.SP));
            default -> false;
        };
    }

    private AsmEffects effects(final AsmNode node) {
        return AsmEffects.analyze((AsmInstructionNode) node, graph.program().target());
    }

    private boolean stable(final List<AsmNode> body, final AsmRegister r) {
        return body.stream().noneMatch(n -> effects(n).writes().stream().anyMatch(r::overlaps));
    }

    private boolean independent(final Loop a, final Loop b) {
        if (a.count != b.count || a.counter != b.counter || a.step.opcode() != SUB || b.step.opcode() != SUB
                || !b.body.stream().allMatch(AsmLoopOptimizer::simple))
            return false;
        for (final var left : a.body) {
            final var x = effects(left);
            for (final var right : b.body) {
                final var y = effects(right);
                for (final var r : x.writes())
                    if (y.reads().stream().anyMatch(r::overlaps) || y.writes().stream().anyMatch(r::overlaps))
                        return false;
                for (final var r : y.writes())
                    if (x.reads().stream().anyMatch(r::overlaps))
                        return false;
            }
        }
        return true;
    }

    private List<AsmNode> transform(final List<AsmNode> nodes) {
        final var out = new ArrayList<AsmNode>();
        for (int i = 0; i < nodes.size();) {
            final var loop = match(nodes, i);
            if (loop == null) {
                out.add(nodes.get(i++));
                continue;
            }
            final var next = match(nodes, loop.end);
            if (!loop.body.stream().allMatch(AsmLoopOptimizer::simple)) {
                if (!unswitch(loop, out))
                    out.addAll(nodes.subList(i, loop.end));
            } else if (next != null && independent(loop, next)) {
                out.add(loop.init);
                out.add(loop.label);
                out.addAll(loop.body);
                out.addAll(next.body);
                out.add(loop.step);
                out.add(loop.branch);
                removed.add(next.label.symbol());
                i = next.end;
                continue;
            } else if (loop.count <= 4 && loop.body.size() <= 8) {
                out.add(loop.init);
                for (int j = 0; j < loop.count; j++) {
                    out.addAll(loop.body);
                    out.add(loop.step);
                }
                removed.add(loop.label.symbol());
            } else if (!hoist(loop, out)) {
                out.addAll(nodes.subList(i, loop.end));
            }
            i = loop.end;
        }
        return out;
    }

    private boolean hoist(final Loop loop, final List<AsmNode> out) {
        if (loop.body.isEmpty())
            return false;
        final var first = (AsmInstructionNode) loop.body.getFirst();
        final var args = first.operands();
        final var rest = loop.body.subList(1, loop.body.size());
        if (!(args.getFirst() instanceof AsmRegister dst) || dst.overlaps(loop.counter) || !stable(rest, dst))
            return false;
        if (first.opcode() == MOV) {
            if (args.getLast() instanceof AsmRegister src && (src.overlaps(loop.counter) || !stable(rest, src)))
                return false;
            out.add(loop.init);
            out.add(first);
            out.add(loop.label);
        } else if (first.opcode() == IMUL && args.size() == 3 && args.get(1) == loop.counter
                && loop.step.opcode() == SUB) {
            // Start one stride ahead. The final counter subtraction replaces all arithmetic flags.
            out.add(loop.init);
            out.add(first);
            out.add(new AsmInstructionNode(ADD, dst, args.getLast()));
            out.add(loop.label);
            out.add(new AsmInstructionNode(SUB, dst, args.getLast()));
        } else {
            return false;
        }
        out.addAll(rest);
        out.add(loop.step);
        out.add(loop.branch);
        return true;
    }

    private boolean unswitch(final Loop loop, final List<AsmNode> out) {
        final var body = loop.body;
        if (loop.step.opcode() != SUB || body.size() < 4
                || !(body.get(0) instanceof AsmInstructionNode test) || test.opcode() != TEST
                || !(body.get(1) instanceof AsmInstructionNode jump)
                || jump.opcode() != JZ && jump.opcode() != JE && jump.opcode() != JNZ && jump.opcode() != JNE)
            return false;
        int split = 2;
        while (split < body.size() && simple(body.get(split)))
            split++;
        if (split == 2 || split == body.size() || !(body.get(split) instanceof AsmLabelNode skip)
                || !privateLabel(skip) || !jumpsTo(jump, skip))
            return false;
        final var conditional = body.subList(2, split);
        final var common = body.subList(split + 1, body.size());
        if (!common.stream().allMatch(AsmLoopOptimizer::simple))
            return false;
        for (final var operand : test.operands())
            if (!(operand instanceof AsmImmediate) && (!(operand instanceof AsmRegister r)
                    || r.overlaps(loop.counter) || !stable(conditional, r) || !stable(common, r)))
                return false;
        String name;
        do {
            name = "agm_loop_end_" + serial++;
        } while (graph.program().symbols().symbols().containsKey(name));
        final var end = new AsmSymbol(name, AsmBinding.LOCAL);
        added.add(end);
        out.add(loop.init);
        out.add(test);
        out.add(jump);
        out.add(loop.label);
        out.addAll(conditional);
        out.addAll(common);
        out.add(loop.step);
        out.add(loop.branch);
        out.add(new AsmInstructionNode(JMP, new AsmSymbolReference(end)));
        out.add(skip);
        out.addAll(common);
        out.add(loop.step);
        out.add(new AsmInstructionNode(loop.branch.opcode(), new AsmSymbolReference(skip.symbol())));
        out.add(new AsmLabelNode(end));
        return true;
    }
}

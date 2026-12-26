package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;

import java.util.*;

/** Instruction indices follow AST visitation order. Edges and block ends use those indices. */
public record AsmControlFlow(AsmProgramNode program, List<Site> sites, List<Block> blocks,
                             Map<AsmSymbol, Integer> labels, boolean layoutSensitive) {
    public Set<Integer> entries() {
        return Set.copyOf(AsmForward.entries(this));
    }

    /** Calls have a separate target and a continuation edge. An unknown exit may leave the graph. */
    public record Site(AsmInstructionNode node, AsmEffects effects, List<Integer> successors,
                       Integer target, boolean unknownExit, boolean adjacentNext) {}
    public record Block(int first, int endExclusive, List<Integer> successors) {}

    public static AsmControlFlow build(final AsmProgramNode program) {
        AsmValidationVisitor.validate(program);
        final var builder = new Builder();
        builder.sensitive = program.origin().isPresent();
        program.accept(builder, null);
        return builder.finish(program);
    }

    private static final class Builder extends AsmAbstractVisitor<Void, Void> {
        private final List<AsmInstructionNode> nodes = new ArrayList<>();
        private final List<AsmSymbol> pending = new ArrayList<>();
        private final Map<AsmSymbol, Integer> labels = new LinkedHashMap<>();
        private final BitSet breaks = new BitSet();
        private final BitSet padding = new BitSet();
        private boolean sensitive;
        private boolean executable;

        @Override
        protected Void visitNode(final AsmNode node, final Void context) {
            switch (node) {
                case AsmSectionNode section -> {
                    boundary();
                    executable = section.section().flags().contains(AsmSectionFlag.EXECUTE);
                }
                case AsmTimesNode times -> sensitive = true;
                case AsmDataNode data -> {
                    sensitive |= executable || !data.references().isEmpty();
                    boundary();
                }
                case AsmReserveNode reserve -> {
                    sensitive |= reserve.difference() != null;
                    boundary();
                }
                case AsmAlignNode align -> {
                    sensitive |= executable && align.fill() != null && align.fill() != 0x90;
                    padding.set(nodes.size());
                }
                case AsmFunctionNode fn -> pending.add(fn.symbol());
                case AsmLabelNode label -> {
                    if (label.position() == null) pending.add(label.symbol());
                    else sensitive = true;
                }
                case AsmInstructionNode instruction -> {
                    for (final var symbol : pending)
                        labels.put(symbol, nodes.size());
                    pending.clear();
                    nodes.add(instruction);
                    // Reordering can put a fixed rel8 destination out of reach.
                    sensitive |= instruction.opcode().requiresPreservedLayout()
                            || instruction.encoding() == AsmInstructionNode.Encoding.NEAR
                            || instruction.encoding() == AsmInstructionNode.Encoding.SIGNED_BYTE
                            || instruction.encoding() == AsmInstructionNode.Encoding.SHORT
                            || instruction.opcode().countedLoop();
                    for (final var operand : instruction.operands()) {
                        if (operand instanceof AsmDifference || operand instanceof AsmSymbolReference ref && ref.addend() != 0
                                || operand instanceof AsmMemory m && (m.disp8() || m.disp32() || m.splitDisplacement() || m.subtract() != null
                                || m.base() == AsmRegister.RIP && m.symbol() == null
                                || m.symbol() != null && m.displacement() != 0))
                            sensitive = true;
                    }
                }
                default -> { }
            }
            return null;
        }

        private void boundary() {
            pending.clear();
            breaks.set(nodes.size());
        }

        private AsmControlFlow finish(final AsmProgramNode program) {
            final var sites = new ArrayList<Site>();
            final var leaders = (BitSet) breaks.clone();
            labels.values().forEach(leaders::set);
            leaders.set(nodes.size());
            for (int i = 0; i < nodes.size(); i++) {
                final var node = nodes.get(i);
                final var effects = AsmEffects.analyze(node, program.target());
                final var flow = effects.flow();
                final boolean fall = flow != AsmEffects.Flow.JUMP && flow != AsmEffects.Flow.RETURN;
                final boolean next = i + 1 < nodes.size() && !breaks.get(i + 1);
                final var edges = new LinkedHashSet<Integer>();
                if (fall && next)
                    edges.add(i + 1);
                if (flow != AsmEffects.Flow.NEXT)
                    leaders.set(i + 1);
                Integer target = null;
                boolean unknown = fall && !next;
                if (flow == AsmEffects.Flow.JUMP || flow == AsmEffects.Flow.BRANCH || flow == AsmEffects.Flow.CALL) {
                    if (!node.operands().isEmpty() && node.operands().getFirst() instanceof AsmSymbolReference ref && ref.addend() == 0)
                        target = labels.get(ref.symbol());
                    if (flow != AsmEffects.Flow.CALL) {
                        if (target == null)
                            unknown = true;
                        else
                            edges.add(target);
                    }
                }
                sites.add(new Site(node, effects, List.copyOf(edges), target, unknown, next && !padding.get(i + 1)));
            }
            final var blocks = new ArrayList<Block>();
            for (int start = 0; start < nodes.size();) {
                final int end = leaders.nextSetBit(start + 1);
                blocks.add(new Block(start, end, sites.get(end - 1).successors()));
                start = end;
            }
            return new AsmControlFlow(program, List.copyOf(sites), List.copyOf(blocks), Map.copyOf(labels), sensitive);
        }
    }
}

package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.x86.*;

import java.util.*;

/** One occurrence-indexed rewrite per snapshot. Candidates still require module verification. */
final class AsmCompressionOrder extends AsmInstructionPass {
    private final Map<Integer, AsmInstructionNode> replacements = new HashMap<>();

    private AsmCompressionOrder(final AsmProgramNode program) {
        super(program);
    }

    @Override
    AsmInstructionNode replace(final int index, final AsmInstructionNode node) {
        return replacements.getOrDefault(index, node);
    }

    // Stable insertion sort by opcode. Every adjacent exchange must commute.
    static AsmProgramNode schedule(final AsmProgramNode program) {
        final var pass = new AsmCompressionOrder(program);
        final var sites = new ArrayList<>(pass.graph.sites());
        for (final var block : pass.graph.blocks()) {
            for (int i = block.first(); i < block.endExclusive(); i++) {
                final var current = sites.get(i);
                if (!AsmScheduler.movable(current)) continue;
                for (int j = i; j > block.first() && pass.graph.sites().get(j - 1).adjacentNext(); j--) {
                    final var prev = sites.get(j - 1);
                    if (!AsmScheduler.movable(prev) || prev.node().opcode().compareTo(current.node().opcode()) <= 0
                            || AsmScheduler.conflict(prev.effects(), current.effects())) break;
                    Collections.swap(sites, j, j - 1);
                }
            }
        }
        for (int i = 0; i < sites.size(); i++)
            if (sites.get(i) != pass.graph.sites().get(i)) pass.replacements.put(i, sites.get(i).node());
        return pass.run();
    }

    static AsmProgramNode lifetime(final AsmProgramNode program) {
        final var pass = new AsmCompressionOrder(program);
        final var observable = EnumSet.allOf(AsmRegister.class);
        observable.removeIf(r -> !r.availableIn(program.target()));
        final var live = AsmLiveness.analyze(pass.graph, new AsmLiveness.Live(observable,
                EnumSet.allOf(org.dru.agm.asm.instruction.AsmEffects.Flag.class)));
        final var sites = pass.graph.sites();
        final var width = program.target().mode() == AsmMode.BITS64 ? AsmOperandSize.QWORD : AsmOperandSize.DWORD;
        for (final var block : pass.graph.blocks()) {
            for (int i = block.first(); i < block.endExclusive(); i++) {
                final var start = sites.get(i);
                if (start.node().opcode() != AsmOpcode.MOV || !AsmScheduler.movable(start)
                        || !(start.node().operands().getFirst() instanceof AsmRegister src)
                        || src.size() != width || start.effects().reads().stream().anyMatch(src::overlaps)) continue;
                for (final var dst : AsmRegister.values()) {
                    if (dst.family() != AsmRegisterFamily.GPR || dst.size() != width || dst.index() >= src.index()
                            || dst.overlaps(AsmRegister.SP) || dst.overlaps(AsmRegister.BP)
                            || !dst.availableIn(program.target()) || live.before().get(i).overlaps(dst)) continue;
                    for (int end = i + 1; end < block.endExclusive() && sites.get(end - 1).adjacentNext(); end++) {
                        final var site = sites.get(end);
                        final var effect = site.effects();
                        if (!AsmScheduler.movable(site) || effect.writes().stream().anyMatch(r -> r.overlaps(src) || r.overlaps(dst))
                                || effect.reads().stream().anyMatch(r -> r.overlaps(dst) || r != src && r.overlaps(src))) break;
                        if (!effect.reads().contains(src) || live.after().get(end).overlaps(src)
                                || live.after().get(end).overlaps(dst)) continue;
                        for (int k = i; k <= end; k++) {
                            final var n = sites.get(k).node();
                            pass.replacements.put(k, n.withOperands(n.operands().stream()
                                    .map(op -> op == src ? dst : op).toList()));
                        }
                        return pass.run();
                    }
                }
            }
        }
        return program;
    }
}

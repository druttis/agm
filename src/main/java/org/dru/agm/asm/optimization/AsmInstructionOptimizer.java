package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Plan disjoint rewrites against one snapshot. Never combine across an entry or padding. */
public final class AsmInstructionOptimizer extends AsmInstructionPass {
    private final Map<Integer, AsmInstructionNode> replacements = new HashMap<>();
    private final BitSet removed = new BitSet();
    private final AsmValues values;
    private final AsmLiveness live;
    private final boolean privateStack;

    private AsmInstructionOptimizer(final AsmProgramNode program, final boolean privateStack) {
        super(program);
        this.privateStack = privateStack;
        values = AsmValues.analyze(graph);
        live = AsmLiveness.analyze(graph);
        for (final var block : graph.blocks()) {
            for (int i = block.first(); i < block.endExclusive(); i++) {
                final var site = graph.sites().get(i);
                if (i + 1 < block.endExclusive() && site.adjacentNext()
                        && pair(i, site.node(), graph.sites().get(i + 1).node()))
                    i++;
                else
                    single(i, site.node());
            }
        }
    }

    public static AsmProgramNode optimize(final AsmProgramNode program, final boolean privateStack) {
        return new AsmInstructionOptimizer(program, privateStack).run();
    }

    @Override
    boolean discard(final int position) {
        return removed.get(position);
    }

    @Override
    AsmInstructionNode replace(final int position, final AsmInstructionNode node) {
        return replacements.getOrDefault(position, node);
    }

    private boolean flagsDead(final int i) {
        if (!Collections.disjoint(live.after().get(i).flags(), AsmEffects.ARITHMETIC))
            return false;
        for (int j = i + 1; j < graph.sites().size(); j++) {
            final var e = graph.sites().get(j).effects();
            if (e.mayTrap() || e.flow() != AsmEffects.Flow.NEXT)
                return false;
            if (e.flagsWritten().containsAll(AsmEffects.ARITHMETIC))
                return true;
        }
        return false;
    }

    private boolean zeroExtends(final AsmRegister r) {
        return graph.program().target().mode() == AsmMode.BITS64 && r.size() == AsmOperandSize.DWORD;
    }

    private boolean privateAccess(final AsmInstructionNode node) {
        if (!privateStack)
            return false;
        for (final var arg : node.operands())
            if (arg instanceof AsmMemory m)
                return m.symbol() == null && m.index() == null
                        && (m.base() == AsmRegister.RSP || m.base() == AsmRegister.ESP)
                        && m.base().size().bits() == graph.program().target().mode().defaultAddressSize().bits();
        return false;
    }

    private boolean pair(final int i, final AsmInstructionNode first, final AsmInstructionNode second) {
        if (first.opcode() != MOV || second.operands().isEmpty())
            return false;
        final var dst = first.operands().getFirst();
        final var src = first.operands().getLast();
        if (second.opcode() == MOV && first.operands().equals(second.operands())) {
            if (dst instanceof AsmRegister r && src instanceof AsmMemory m && m.base() != null
                    && r.overlaps(m.base()))
                return false;
            if (dst instanceof AsmRegister && src instanceof AsmRegister || privateAccess(first)) {
                removed.set(i + 1);
                return true;
            }
        }
        if (!(dst instanceof AsmRegister r) || second.operands().getFirst() != r)
            return false;
        final var rhs = second.operands().getLast();
        if (second.opcode() == MOV && !(src instanceof AsmMemory) && !(rhs instanceof AsmMemory)
                && !(src instanceof AsmSymbolReference) && !live.after().get(i).overlaps(r)) {
            removed.set(i);
            return true;
        }
        if (second.opcode() != ADD && second.opcode() != SUB || !(rhs instanceof AsmImmediate k)
                || !flagsDead(i + 1))
            return false;
        if (src instanceof AsmImmediate && values.after().containsKey(i + 1)) {
            final var value = values.after().get(i + 1).constant(r);
            if (value.isEmpty())
                return false;
            replacements.put(i, new AsmInstructionNode(MOV, r, new AsmImmediate(value.getAsLong())));
        } else if (src instanceof AsmRegister base && r.size().bits() >= 32) {
            final long displacement = second.opcode() == ADD ? k.value() : -k.value();
            final var address = new AsmMemory(r.size(), base, displacement);
            if (!address.availableIn(graph.program().target()))
                return false;
            replacements.put(i, new AsmInstructionNode(LEA, r, address));
        } else {
            return false;
        }
        removed.set(i + 1);
        return true;
    }

    private void single(final int i, final AsmInstructionNode node) {
        final var args = node.operands();
        if (args.size() < 2 || !(args.getFirst() instanceof AsmRegister r))
            return;
        if (node.opcode() == LEA && args.getLast() instanceof AsmMemory m && m.base() != null
                && m.base() != AsmRegister.RIP && m.base().size() == r.size()
                && m.index() == null && m.symbol() == null && m.displacement() == 0) {
            replacements.put(i, new AsmInstructionNode(MOV, r, m.base()));
            return;
        }
        if (!(args.getLast() instanceof AsmImmediate imm) || !flagsDead(i))
            return;
        final long value = imm.value();
        if (node.opcode() == IMUL && args.size() == 3 && args.get(1) == r
                && value > 1 && Long.bitCount(value) == 1) {
            replacements.put(i, new AsmInstructionNode(SHL, r, new AsmImmediate(Long.numberOfTrailingZeros(value))));
            return;
        }
        final boolean identity = switch (node.opcode()) {
            case ADD, SUB, OR, XOR -> value == 0;
            case AND -> value == -1;
            default -> false;
        };
        if (identity) {
            if (zeroExtends(r))
                replacements.put(i, new AsmInstructionNode(MOV, r, r));
            else
                removed.set(i);
        }
    }
}

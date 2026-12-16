package org.dru.agm.asm.analysis;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Instruction indices refer to the control-flow graph. Transfers include tail edges. */
public record AsmCallGraph(Map<AsmSymbol, Set<AsmSymbol>> transfers,
                           Map<Integer, AsmSymbol> calls, Set<Integer> unknownCalls,
                           Map<AsmSymbol, Set<AsmRegister>> clobbers) {
    public boolean mayClobber(final int site, final AsmRegister register) {
        return callClobbers(site).stream().anyMatch(register::overlaps);
    }

    public Set<AsmRegister> callClobbers(final int site) {
        if (unknownCalls.contains(site))
            return Set.copyOf(EnumSet.allOf(AsmRegister.class));
        return clobbers.get(Objects.requireNonNull(calls.get(site), "Not a call"));
    }

    private static <T> Map<AsmSymbol, Set<T>> freeze(final Map<AsmSymbol, Set<T>> map) {
        map.replaceAll((key, values) -> Set.copyOf(values));
        return Map.copyOf(map);
    }

    public static AsmCallGraph analyze(final AsmControlFlow graph) {
        final var owners = new ArrayList<AsmSymbol>();
        final var edges = new LinkedHashMap<AsmSymbol, Set<AsmSymbol>>();
        final var writes = new HashMap<AsmSymbol, Set<AsmRegister>>();
        graph.program().accept(new AsmAbstractVisitor<Void, AsmSymbol>() {
            @Override
            public Void visitFunctionNode(final AsmFunctionNode fn, final AsmSymbol context) {
                edges.put(fn.symbol(), new HashSet<>());
                writes.put(fn.symbol(), EnumSet.noneOf(AsmRegister.class));
                return fn.body().accept(this, fn.symbol());
            }

            @Override
            public Void visitInstructionNode(final AsmInstructionNode node, final AsmSymbol owner) {
                owners.add(owner);
                return null;
            }
        }, null);
        final var calls = new HashMap<Integer, AsmSymbol>();
        final var unknown = new HashSet<Integer>();
        for (int i = 0; i < owners.size(); i++) {
            final var site = graph.sites().get(i);
            final var owner = owners.get(i);
            final boolean call = site.node().opcode() == CALL;
            if (call) {
                if (site.node().operands().getFirst() instanceof AsmSymbolReference ref
                        && ref.addend() == 0 && edges.containsKey(ref.symbol()) && site.target() != null
                        && ref.symbol().equals(owners.get(site.target())))
                    calls.put(i, ref.symbol());
                else
                    unknown.add(i);
            }
            if (owner == null)
                continue;
            final var out = edges.get(owner);
            final var regs = writes.get(owner);
            regs.addAll(site.effects().writes());
            if (calls.containsKey(i))
                out.add(calls.get(i));
            if (unknown.contains(i) || site.unknownExit() || graph.layoutSensitive())
                regs.addAll(EnumSet.allOf(AsmRegister.class));
            for (final int next : site.successors()) {
                final var other = owners.get(next);
                if (other == null)
                    regs.addAll(EnumSet.allOf(AsmRegister.class));
                else if (!owner.equals(other))
                    out.add(other);
            }
        }
        boolean changed;
        do {
            changed = false;
            for (final var edge : edges.entrySet())
                for (final var target : edge.getValue())
                    changed |= writes.get(edge.getKey()).addAll(writes.get(target));
        } while (changed);
        return new AsmCallGraph(freeze(edges), Map.copyOf(calls), Set.copyOf(unknown), freeze(writes));
    }
}

package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.AsmControlFlow;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.x86.*;

import java.util.*;
import java.util.function.Function;

/** Colors whole-module live ranges. Fixed register families remain reserved. */
public final class AsmRegisterAllocator {
    private final List<AsmInstructionNode> original = new ArrayList<>();
    private final Map<AsmVirtualRegister, BitSet> ranges = new LinkedHashMap<>();
    private final Set<AsmRegister> reserved = EnumSet.noneOf(AsmRegister.class);
    private final BitSet calls = new BitSet();
    private final Set<AsmVirtualRegister> noRex = new HashSet<>();

    private AsmRegisterAllocator() {}

    public static AsmProgramNode allocate(final AsmProgramNode program, final AsmCallingConvention convention) {
        if (program.target().mode() != convention.mode())
            throw new IllegalArgumentException("Calling convention mode mismatch");
        return new AsmRegisterAllocator().run(AsmX87Planner.lower(program), convention);
    }

    private static AsmRegister view(final int index, final AsmVirtualRegister v) {
        for (final var reg : AsmRegister.values())
            if (reg.family() == v.family() && reg.index() == index
                    && reg.bitOffset() == 0 && reg.size() == v.size())
                return reg;
        return null;
    }

    private static AsmProgramNode substitute(final AsmProgramNode program,
                                            final Function<AsmVirtualRegister, AsmRegister> mapping) {
        return new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode node, final Void context) {
                return node.withOperands(node.operands().stream().map(operand ->
                        operand instanceof AsmVirtualRegister v ? mapping.apply(v) : operand).toList());
            }
        }.visitProgramNode(program, null);
    }

    private void reserve(final AsmRegister reg) {
        if (reg != null)
            reserved.add(reg);
    }

    private AsmProgramNode run(final AsmProgramNode program, final AsmCallingConvention convention) {
        program.accept(new AsmAbstractVisitor<Void, Void>() {
            @Override
            public Void visitInstructionNode(final AsmInstructionNode node, final Void context) {
                for (final var operand : node.operands()) {
                    if (operand instanceof AsmVirtualRegister v)
                        ranges.computeIfAbsent(v, key -> new BitSet());
                    if (operand instanceof AsmRegister r) {
                        reserve(r);
                        if (r.forbidsRex())
                            for (final var other : node.operands())
                                if (other instanceof AsmVirtualRegister v)
                                    noRex.add(v);
                    }
                    if (operand instanceof AsmMemory m) {
                        reserve(m.base());
                        reserve(m.index());
                    }
                }
                original.add(node);
                return null;
            }
        }, null);
        // A low register selects the form without introducing extra REX constraints.
        final var probe = substitute(program, v -> view(0, v));
        final var graph = AsmControlFlow.build(probe);
        if (ranges.isEmpty())
            return program;
        if (graph.layoutSensitive())
            throw new IllegalArgumentException("Cannot allocate across opaque code or fixed offsets");
        for (int i = 0; i < original.size(); i++) {
            final var site = graph.sites().get(i);
            final var implicit = AsmEffects.implicitOnly(site.node(), program.target());
            implicit.reads().forEach(this::reserve);
            implicit.writes().forEach(this::reserve);
            if (implicit.flow() == AsmEffects.Flow.CALL)
                calls.set(i);
            if (site.unknownExit() && (implicit.flow() == AsmEffects.Flow.JUMP
                    || implicit.flow() == AsmEffects.Flow.BRANCH))
                throw new IllegalArgumentException("Unknown jump target during allocation");
        }
        ranges.forEach((v, range) -> computeRange(graph, v, range));
        for (final var v : ranges.keySet())
            if (v.family() == AsmRegisterFamily.MMX)
                for (int i = ranges.get(v).nextSetBit(0); i >= 0; i = ranges.get(v).nextSetBit(i + 1))
                    if (original.get(i).opcode() == AsmOpcode.EMMS
                            || graph.sites().get(i).effects().fpuState() == AsmEffects.FpuState.X87)
                        throw new IllegalStateException("MMX live across x87 state change");
        final var colors = new AsmInterferenceGraph(ranges, original);
        final var choices = colors.color(v -> candidates(v, program.target(), convention));
        if (choices.size() != ranges.size())
            return spill(program, graph, convention);
        final var result = new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode node, final Void context) {
                final var args = node.operands();
                if (node.opcode() == AsmOpcode.MOV && args.getFirst() instanceof AsmVirtualRegister a
                        && args.getLast() instanceof AsmVirtualRegister b && choices.get(a) == choices.get(b))
                    return new AsmBlockNode(List.of());
                return node.withOperands(args.stream().map(o ->
                        o instanceof AsmVirtualRegister v ? choices.get(v) : o).toList());
            }
        }.visitProgramNode(program, null);
        AsmValidationVisitor.validate(result);
        return result;
    }

    private List<AsmRegister> candidates(final AsmVirtualRegister v, final AsmTarget target,
                                        final AsmCallingConvention convention) {
        final var pool = new ArrayList<AsmRegister>();
        final boolean crosses = ranges.get(v).intersects(calls);
        if (v.family() == AsmRegisterFamily.GPR) {
            if (!crosses)
                pool.addAll(convention.volatileRegisters());
            pool.addAll(convention.savedRegisters());
        } else if (!crosses) {
            final int limit = v.family() == AsmRegisterFamily.XMM && convention.mode() == AsmMode.BITS64 ? 6 : 8;
            for (int i = 0; i < limit; i++)
                pool.add(view(i, v));
        }
        final var result = new ArrayList<AsmRegister>();
        for (final var family : pool) {
            final var r = view(family.index(), v);
            if (r != null && r.availableIn(target) && (!r.requiresRex() || !noRex.contains(v))
                    && reserved.stream().noneMatch(family::overlaps))
                result.add(r);
        }
        return result;
    }

    private AsmProgramNode spill(final AsmProgramNode program, final AsmControlFlow graph,
                                 final AsmCallingConvention convention) {
        return AsmSpillPlan.lower(program, graph, original, v -> candidates(v, program.target(), convention));
    }

    private void computeRange(final AsmControlFlow graph, final AsmVirtualRegister v, final BitSet range) {
        final var writes = new BitSet();
        final var reads = new BitSet();
        for (int i = 0; i < original.size(); i++) {
            final var node = original.get(i);
            final var form = AsmInstructions.resolve(graph.sites().get(i).node(), graph.program().target());
            for (int j = 0; j < node.operands().size(); j++) {
                if (!v.equals(node.operands().get(j)))
                    continue;
                final var access = form.operands().get(j).access();
                if (access != AsmAccess.WRITE)
                    reads.set(i);
                if (access != AsmAccess.READ)
                    writes.set(i);
            }
        }
        range.or(reads);
        boolean changed;
        do {
            changed = false;
            for (int i = original.size() - 1; i >= 0; i--) {
                if (!writes.get(i) && !range.get(i)
                        && graph.sites().get(i).successors().stream().anyMatch(range::get)) {
                    range.set(i);
                    changed = true;
                }
            }
        } while (changed);
        if (range.get(0))
            throw new IllegalArgumentException("Virtual register live at entry: " + v);
        for (final var entry : graph.labels().entrySet())
            if (entry.getKey().binding() == org.dru.agm.asm.module.AsmBinding.GLOBAL && range.get(entry.getValue()))
                throw new IllegalArgumentException("Virtual register live at global entry: " + v);
        for (int i = calls.nextSetBit(0); i >= 0; i = calls.nextSetBit(i + 1)) {
            final var target = graph.sites().get(i).target();
            if (target != null && range.get(target))
                throw new IllegalArgumentException("Virtual register live at call target: " + v);
        }
        range.or(writes);
        // A callee in this module could itself allocate the same saved register.
        if (range.intersects(calls))
            range.set(0, original.size());
    }
}

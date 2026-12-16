package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.AsmControlFlow;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.x86.*;

import java.util.*;
import java.util.function.Function;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Split at instruction boundaries under pressure in a single straight-line leaf.
 * The private frame is referenced only by generated loads and stores. */
final class AsmSpillPlan {
    private final Map<AsmVirtualRegister, AsmOperand> homes = new HashMap<>();
    private final BitSet busy = new BitSet();
    private final List<List<AsmNode>> fragments = new ArrayList<>();
    private final AsmRegister sp;
    private final AsmTarget target;
    private int peak;

    private AsmSpillPlan(final AsmRegister sp, final AsmTarget target) {
        this.sp = sp;
        this.target = target;
    }

    static AsmProgramNode lower(final AsmProgramNode program, final AsmControlFlow graph,
                                final List<AsmInstructionNode> nodes,
                                final Function<AsmVirtualRegister, List<AsmRegister>> palette) {
        final var mode = program.target().mode();
        final var plan = new AsmSpillPlan(mode == AsmMode.BITS64 ? AsmRegister.RSP : AsmRegister.ESP, program.target());
        if (mode == AsmMode.BITS16 || graph.blocks().size() != 1 || nodes.getLast().opcode() != RET)
            throw new IllegalStateException("Spilling requires a single 32/64-bit leaf block ending in RET");
        final var forms = new ArrayList<AsmForm>();
        for (int i = 0; i < nodes.size(); i++) {
            final var site = graph.sites().get(i);
            final var e = site.effects();
            if (i < nodes.size() - 1 && (e.flow() != AsmEffects.Flow.NEXT || e.readsMemory() || e.writesMemory()
                    || e.reads().stream().anyMatch(plan.sp::overlaps) || e.writes().stream().anyMatch(plan.sp::overlaps)))
                throw new IllegalStateException("Cannot relocate existing stack or memory accesses");
            forms.add(AsmInstructions.resolve(site.node(), program.target()));
        }
        final var live = new HashSet<AsmVirtualRegister>();
        final var save = new ArrayList<Set<AsmVirtualRegister>>();
        final var expire = new ArrayList<Set<AsmVirtualRegister>>();
        for (int i = nodes.size() - 1; i >= 0; i--) {
            final var args = nodes.get(i).operands();
            final var specs = forms.get(i).operands();
            final var needed = new HashSet<AsmVirtualRegister>();
            for (int j = 0; j < args.size(); j++)
                if (args.get(j) instanceof AsmVirtualRegister v && specs.get(j).access() != AsmAccess.READ
                        && live.remove(v))
                    needed.add(v);
            final var lastReads = new HashSet<AsmVirtualRegister>();
            for (int j = 0; j < args.size(); j++)
                if (args.get(j) instanceof AsmVirtualRegister v && specs.get(j).access() != AsmAccess.WRITE
                        && live.add(v))
                    lastReads.add(v);
            expire.add(lastReads);
            save.add(needed);
        }
        for (int i = 0; i < nodes.size(); i++)
            plan.split(nodes.get(i), forms.get(i), palette, save.get(nodes.size() - 1 - i),
                    expire.get(nodes.size() - 1 - i));
        return plan.emit(program);
    }

    private void split(final AsmInstructionNode node, final AsmForm form,
                       final Function<AsmVirtualRegister, List<AsmRegister>> palette,
                       final Set<AsmVirtualRegister> save, final Set<AsmVirtualRegister> expire) {
        final var args = node.operands();
        if (node.opcode() == MOV && args.getFirst() instanceof AsmVirtualRegister v
                && args.getLast() instanceof AsmImmediate constant) {
            release(v);
            if (save.contains(v))
                homes.put(v, constant);
            fragments.add(new ArrayList<>());
            return;
        }
        final var colors = new LinkedHashMap<AsmVirtualRegister, AsmRegister>();
        // A spilled source can often be consumed directly, including with a one-register palette.
        if (args.size() == 2 && args.getFirst() instanceof AsmVirtualRegister dst
                && args.getLast() instanceof AsmVirtualRegister src && !dst.equals(src)
                && form.operands().getLast().access() == AsmAccess.READ && homes.containsKey(src)) {
            final var home = homes.get(src);
            final var possible = palette.apply(dst);
            if (!possible.isEmpty() && AsmInstructions.forms(node.opcode()).stream().anyMatch(f ->
                    f.matches(new AsmInstructionNode(node.opcode(), possible.getFirst(), home), target))) {
                final var rewritten = new AsmInstructionNode(node.opcode(), dst, home);
                split(rewritten, form, palette, save, expire);
                if (expire.contains(src))
                    release(src);
                return;
            }
        }
        final var part = new ArrayList<AsmNode>();
        fragments.add(part);
        final var reads = new LinkedHashSet<AsmVirtualRegister>();
        final var writes = new LinkedHashSet<AsmVirtualRegister>();
        for (int i = 0; i < args.size(); i++) {
            if (!(args.get(i) instanceof AsmVirtualRegister v))
                continue;
            if (v.family() != AsmRegisterFamily.GPR)
                throw new IllegalStateException("SIMD spilling is not supported");
            final var access = form.operands().get(i).access();
            if (access != AsmAccess.WRITE)
                reads.add(v);
            if (access != AsmAccess.READ)
                writes.add(v);
            colors.computeIfAbsent(v, key -> palette.apply(key).stream()
                    .filter(r -> colors.values().stream().noneMatch(r::overlaps)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Insufficient simultaneous operands for " + node.opcode())));
        }
        for (final var v : reads) {
            final var home = homes.get(v);
            if (home == null)
                throw new IllegalStateException("Uninitialized temporary " + v);
            part.add(new AsmInstructionNode(MOV, colors.get(v), home));
        }
        part.add(node.withOperands(args.stream().map(o ->
                o instanceof AsmVirtualRegister v ? colors.get(v) : o).toList()));
        expire.forEach(this::release);
        for (final var v : writes) {
            release(v);
            if (save.contains(v)) {
                final int slot = busy.nextClearBit(0);
                busy.set(slot);
                peak = Math.max(peak, slot + 1);
                final var memory = new AsmMemory(v.size(), sp, 8L * slot);
                homes.put(v, memory);
                part.add(new AsmInstructionNode(MOV, memory, colors.get(v)));
            }
        }
    }

    private void release(final AsmVirtualRegister v) {
        if (homes.remove(v) instanceof AsmMemory m)
            busy.clear((int) (m.displacement() / 8));
    }

    private AsmProgramNode emit(final AsmProgramNode program) {
        if (peak > 508)
            throw new IllegalStateException("Spill frame requires stack probing");
        if (peak != 0) {
            // Return address consumes eight bytes at Win64 entry. Keep the body aligned.
            final int bytes = sp == AsmRegister.RSP ? ((peak * 8 + 7) & ~15) + 8 : peak * 8;
            fragments.getFirst().addFirst(new AsmInstructionNode(LEA, sp, new AsmMemory(sp.size(), sp, -bytes)));
            fragments.getLast().addFirst(new AsmInstructionNode(LEA, sp, new AsmMemory(sp.size(), sp, bytes)));
        }
        final var result = new AsmRewriterVisitor<Void>() {
            private int index;

            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode node, final Void context) {
                final var part = fragments.get(index++);
                return part.size() == 1 ? part.getFirst() : new AsmBlockNode(part);
            }
        }.visitProgramNode(program, null);
        AsmValidationVisitor.validate(result);
        return result;
    }
}

package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.verification.AsmVerification.Verdict.*;

/** Local proofs assume relocatable code with symbolic entry points. See INSTRUCTIONS.md. */
public final class AsmLocalSize {
    public record Contract(boolean readableWords, boolean volatileReturnFlags, int x87Depth) {
        public Contract {
            if (x87Depth < -1 || x87Depth > 8) throw new IllegalArgumentException("Invalid x87 depth");
        }
    }

    public record Trial(String rule, AsmInstructionNode at, AsmVerification.Verdict verdict,
                        String reason, AsmProgramNode candidate) {
        /** Approximate instruction bytes before branch relaxation and padding. */
        public int estimatedSaving() {
            return switch (rule) {
                case "reuse-value" -> at.operands().getLast() instanceof AsmSymbolReference
                        && ((AsmRegister) at.operands().getFirst()).size() == AsmOperandSize.QWORD ? 7 : 3;
                case "zero32" -> 1;
                case "symbol-add" -> 6;
                case "fxch-pair" -> 4;
                case "shared-tail", "test-byte", "fallthrough", "self-move", "known-branch", "block-order", "branch-tail" -> 2;
                default -> 0;
            };
        }
    }

    private final AsmProgramNode program;
    private final AsmControlFlow graph;
    private final AsmLiveness live;
    private final Contract contract;
    private final List<Trial> trials = new ArrayList<>();
    private final Map<AsmInstructionNode, Integer> positions = new IdentityHashMap<>();

    private AsmLocalSize(final AsmProgramNode program, final Contract contract) {
        this.program = program;
        this.contract = contract;
        graph = AsmControlFlow.build(program);
        live = contract.volatileReturnFlags() ? AsmLiveness.analyze(graph,
                new AsmLiveness.Live(EnumSet.allOf(AsmRegister.class), Set.of(Flag.DF))) : AsmLiveness.analyze(graph);
        for (int i = 0; i < graph.sites().size(); i++)
            positions.put(graph.sites().get(i).node(), i);
    }

    public static List<Trial> analyze(final AsmProgramNode program, final Contract contract) {
        final var search = new AsmLocalSize(program, contract);
        if (program.target().mode() == AsmMode.BITS16 || search.graph.sites().isEmpty()) return List.of();
        final var code = new HashSet<AsmSymbol>();
        for (final var section : program.sections())
            if (section.section().flags().contains(AsmSectionFlag.EXECUTE))
                for (final var node : section.children())
                    if (node instanceof AsmLabelNode label) code.add(label.symbol());
        final var refs = AsmSymbolAnalysisVisitor.analyze(program);
        if (search.graph.sites().stream().anyMatch(site -> site.node().opcode().requiresPreservedLayout()
                || site.node().encoding() == AsmInstructionNode.Encoding.NEAR
                || site.node().encoding() == AsmInstructionNode.Encoding.SIGNED_BYTE
                || site.node().operands().stream().anyMatch(o -> o instanceof AsmDifference || o instanceof AsmMemory m
                        && (m.disp8() || m.disp32() || m.splitDisplacement() || m.subtract() != null)))
                || program.origin().isPresent() || program.sections().stream().flatMap(s -> s.children().stream())
                .anyMatch(n -> n instanceof AsmLabelNode l && l.position() != null
                        || n instanceof AsmReserveNode reserve && reserve.difference() != null
                        || n instanceof AsmDataNode data && data.subtrahends().values().stream().anyMatch(code::contains))
                || search.positions.size() != search.graph.sites().size()
                || program.sections().stream().filter(s -> s.section().flags().contains(AsmSectionFlag.EXECUTE))
                .flatMap(s -> s.children().stream()).anyMatch(n -> !(n instanceof AsmLabelNode
                        || n instanceof AsmInstructionNode || n instanceof AsmAlignNode a
                        && (a.fill() == null || a.fill() == 0x90)))
                || refs.references().stream().anyMatch(r -> code.contains(r.symbol())
                && (r.addend() != 0 || r.use() == AsmSymbolAnalysisVisitor.Use.MEMORY))) {
            return List.of(new Trial("layout", search.graph.sites().getFirst().node(), INCONCLUSIVE,
                    "Requires flat unambiguous code without observable bytes or interior addresses", program));
        }
        for (final var section : program.sections())
            if (section.section().flags().contains(AsmSectionFlag.EXECUTE)) search.scan(section, code);
        search.trials.sort(Comparator.comparingInt(Trial::estimatedSaving).reversed());
        return List.copyOf(search.trials);
    }

    private void scan(final AsmSectionNode section, final Set<AsmSymbol> code) {
        final var nodes = section.children();
        record Step(AsmOpcode opcode, List<AsmOperand> operands) {}
        final var tails = new HashMap<List<Step>, AsmSymbol>();
        for (int i = 0; i < nodes.size(); i++) {
            if (!(nodes.get(i) instanceof AsmInstructionNode n)) continue;
            reuseValue(section, i, n);
            if ((n.opcode() == JMP || AsmBranchOptimizer.inverse(n.opcode()) != null)
                    && n.operands().getFirst() instanceof AsmSymbolReference ref && ref.addend() == 0)
                branches(section, i, n, ref.symbol());
            if (program.target().mode() == AsmMode.BITS64) {
                narrowZero(section, i, n);
                continue;
            }
            final int p = positions.get(n);
            final var site = graph.sites().get(p);
            if (n.opcode() == MOV && n.operands().getFirst() instanceof AsmRegister dst
                    && dst.size() == AsmOperandSize.DWORD && dst != AsmRegister.ESP
                    && n.operands().getLast() instanceof AsmSymbolReference ref
                    && i + 1 < nodes.size() && nodes.get(i + 1) instanceof AsmInstructionNode add
                    && add.opcode() == ADD && add.operands().getFirst() == dst
                    && add.operands().getLast() instanceof AsmImmediate k) {
                // Both COFF DIR32 and ADD compute modulo 2^32. No entry between instructions.
                if (code.contains(ref.symbol())) {
                    trials.add(new Trial("symbol-add", n, INCONCLUSIVE, "Possible interior code address", program));
                } else if (i + 2 < nodes.size() && nodes.get(i + 2) instanceof AsmInstructionNode kill
                        && overwritesFlags(kill)) {
                    final long offset = (int) (ref.addend() + k.value());
                    accept("symbol-add", section, i, 2, new AsmInstructionNode(MOV, dst,
                            new AsmSymbolReference(ref.symbol(), offset)), "DIR32 addend, flags overwritten before use");
                } else trials.add(new Trial("symbol-add", n, INCONCLUSIVE,
                        "Flags may be observed before an unconditional overwrite", program));
            }
            if (AsmPeepholeVisitor.redundantMove(n, AsmMode.BITS32))
                accept("self-move", section, i, 1, null, "Identical register lanes");
            if (n.opcode() == JMP && site.adjacentNext() && Integer.valueOf(p + 1).equals(site.target())
                    && i + 1 < nodes.size() && nodes.get(i + 1) instanceof AsmLabelNode)
                accept("fallthrough", section, i, 1, null, "Direct jump to next instruction");
            if (n.opcode() == TEST && n.operands().getFirst() instanceof AsmMemory m
                    && m.size() == AsmOperandSize.WORD && n.operands().getLast() instanceof AsmImmediate imm)
                test(section, i, m, (int) imm.value() & 65535, live.after().get(p).flags());
            if (n.opcode() == FXCH && i + 1 < nodes.size() && nodes.get(i + 1) instanceof AsmInstructionNode next
                    && next.opcode() == FXCH && n.operands().equals(next.operands()))
                exchange(section, i, p);
            if (n.opcode() != RET || !n.operands().isEmpty()) continue;
            final var key = new ArrayList<Step>();
            for (int j = i - 1; j >= 0 && j >= i - 4; j--) {
                if (!(nodes.get(j) instanceof AsmInstructionNode a)) break;
                final var effects = AsmEffects.analyze(a, program.target());
                if (effects.flow() != AsmEffects.Flow.NEXT || effects.mayTrap()
                        || a.operands().stream().anyMatch(AsmSymbolReference.class::isInstance)) break;
                key.add(new Step(a.opcode(), a.operands()));
                final var target = tails.get(key);
                if (target != null)
                    accept("shared-tail", section, j, i - j + 1, new AsmInstructionNode(JMP,
                            new AsmSymbolReference(target)), "Identical register suffix and RET, unchanged stack");
                if (j > 0 && nodes.get(j - 1) instanceof AsmLabelNode label)
                    tails.putIfAbsent(List.copyOf(key), label.symbol());
            }
        }
    }

    private void branches(final AsmSectionNode section, final int i, final AsmInstructionNode jump,
                          final AsmSymbol target) {
        final var nodes = section.children();
        final boolean conditional = jump.opcode() != JMP;
        if (conditional && i > 0) {
            final var taken = AsmBranchOptimizer.known(nodes.get(i - 1), jump.opcode());
            if (taken != null) {
                accept("known-branch", section, i, 1, taken ? new AsmInstructionNode(JMP, jump.operands()) : null,
                        "Adjacent flag definition forces branch " + taken);
                return;
            }
        }
        if (i + 1 >= nodes.size() || conditional != (nodes.get(i + 1) instanceof AsmInstructionNode)) return;
        final var changed = new ArrayList<>(nodes);
        if (conditional ? AsmBranchOptimizer.mergeTail(changed, i, target)
                : AsmBranchOptimizer.reorder(changed, i, target))
            record(conditional ? "branch-tail" : "block-order", section, changed, jump,
                    "Closed RET blocks preserve all symbolic entries and stack operations");
    }

    // A label, call or any intervening instruction ends the proof window.
    private void reuseValue(final AsmSectionNode section, final int i, final AsmInstructionNode n) {
        if (i == 0 || n.opcode() != MOV || !(n.operands().getFirst() instanceof AsmRegister dst)
                || dst.size().bits() < 32 || !(n.operands().getLast() instanceof AsmImmediate
                || n.operands().getLast() instanceof AsmSymbolReference)
                || !(section.children().get(i - 1) instanceof AsmInstructionNode previous)
                || previous.opcode() != MOV || !(previous.operands().getFirst() instanceof AsmRegister src)
                || src.size() != dst.size() || src == dst || !previous.operands().getLast().equals(n.operands().getLast()))
            return;
        accept("reuse-value", section, i, 1, new AsmInstructionNode(MOV, dst, src),
                "Adjacent equal literal or relocation, same width and unchanged flags");
    }

    private void narrowZero(final AsmSectionNode section, final int i, final AsmInstructionNode n) {
        if (n.opcode() != XOR || !(n.operands().getFirst() instanceof AsmRegister dst)
                || dst.size() != AsmOperandSize.QWORD || dst != n.operands().getLast()) return;
        if (dst.index() >= 8) {
            trials.add(new Trial("zero32", n, INCONCLUSIVE, "Extended register still requires REX", program));
            return;
        }
        final var low = AsmRegister.valueOf("E" + dst.name().substring(1));
        final var replacement = new AsmInstructionNode(XOR, low, low);
        final var proof = AsmVerification.check(fragment(List.of(n)), fragment(List.of(replacement)),
                new AsmFlow.Limits(4, 2));
        if (proof.verdict() == PROVED)
            accept("zero32", section, i, 1, replacement, "Z3: same flags and implicit zero extension");
        else trials.add(new Trial("zero32", n, proof.verdict(), proof.reason(), program));
    }

    private boolean overwritesFlags(final AsmInstructionNode node) {
        final var e = AsmEffects.analyze(node, program.target());
        return !e.mayTrap() && e.flow() == AsmEffects.Flow.NEXT && e.flagsRead().isEmpty()
                && e.flagsWritten().containsAll(AsmEffects.ARITHMETIC);
    }

    private void test(final AsmSectionNode section, final int i, final AsmMemory m, final int mask,
                      final Set<Flag> flags) {
        final var node = (AsmInstructionNode) section.children().get(i);
        final int shift = mask > 255 ? 8 : 0;
        if (shift == 8 && (mask & 255) != 0) return;
        if (!contract.readableWords() || m.addressSizeIn(AsmMode.BITS32) == AsmAddressSize.BITS16 || m.symbol() != null
                || m.base() == null || m.displacement() > Integer.MAX_VALUE - 1
                || m.displacement() < Integer.MIN_VALUE) {
            trials.add(new Trial("test-byte", node, INCONCLUSIVE,
                    "Requires ordinary readable nonwrapping words and 32-bit base addressing", program));
            return;
        }
        // CF and OF are cleared, AF is undefined in both forms. ZF, SF and PF depend on the result.
        for (int word = 0; word <= 65535; word++) {
            final int a = word & mask;
            final int b = (word >>> shift) & (mask >>> shift);
            if ((a == 0) != (b == 0) || flags.contains(Flag.SF) && (a >>> 15) != (b >>> 7)
                    || flags.contains(Flag.PF) && ((Integer.bitCount(a & 255) ^ Integer.bitCount(b)) & 1) != 0) {
                trials.add(new Trial("test-byte", node, COUNTEREXAMPLE,
                        "Live flags " + flags + " differ for word " + word, program));
                return;
            }
        }
        final var address = new AsmMemory(AsmOperandSize.BYTE, m.addressSize(), m.base(), m.index(),
                m.scale(), m.displacement() + shift / 8, null);
        accept("test-byte", section, i, 1, new AsmInstructionNode(TEST, address, new AsmImmediate(mask >>> shift)),
                "65536 words, live flags " + flags);
    }

    private void exchange(final AsmSectionNode section, final int i, final int p) {
        final var node = (AsmInstructionNode) section.children().get(i);
        if (contract.x87Depth() >= 0 && graph.blocks().size() == 1 && graph.labels().isEmpty()) {
            final var facts = AsmX87Stack.analyze(graph, contract.x87Depth());
            final var state = facts.before().get(p);
            if (state != null && state.status() == AsmX87Stack.Status.KNOWN) {
                final var pair = fragment(section.children().subList(i, i + 2));
                final var result = AsmX87Symbolic.verify(pair, fragment(List.of()), state.slots().size(),
                        AsmX87Symbolic.Observation.IGNORE_STATUS);
                if (result == AsmSymbolic.Result.EQUIVALENT) {
                    accept("fxch-pair", section, i, 2, null, "Z3 x87 stack, valid slots, status unobserved");
                    return;
                }
            }
        }
        trials.add(new Trial("fxch-pair", node, INCONCLUSIVE, "Unknown stack or observable status", program));
    }

    private AsmProgramNode fragment(final List<AsmNode> nodes) {
        return new AsmProgramNode(program.target(), new AsmSymbolTable(List.of(), List.of()),
                List.of(new AsmSectionNode(AsmSection.TEXT, nodes)));
    }

    private void accept(final String rule, final AsmSectionNode section, final int index, final int count,
                        final AsmInstructionNode replacement, final String reason) {
        final var children = new ArrayList<>(section.children());
        final var at = (AsmInstructionNode) children.get(index);
        children.subList(index, index + count).clear();
        if (replacement != null) children.add(index, replacement);
        record(rule, section, children, at, reason);
    }

    private void record(final String rule, final AsmSectionNode section, final List<AsmNode> children,
                        final AsmInstructionNode at, final String reason) {
        final var sections = new ArrayList<>(program.sections());
        sections.set(sections.indexOf(section), section.withChildren(children));
        trials.add(new Trial(rule, at, PROVED, reason, program.withSections(sections)));
    }
}

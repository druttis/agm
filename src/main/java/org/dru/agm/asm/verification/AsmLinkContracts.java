package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmEffects;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Win32 data addresses and complete caller-visible effects of returning external calls.
 * Unused input GPRs can name universally quantified, possibly overlapping addresses. */
public record AsmLinkContracts(Map<AsmSymbol, Long> addresses, Map<AsmSymbol, AsmSequence> calls,
                               Map<AsmSymbol, AsmRegister> symbolicBases) {
    public static final AsmLinkContracts NONE = new AsmLinkContracts(Map.of(), Map.of());

    public AsmLinkContracts(final Map<AsmSymbol, Long> addresses, final Map<AsmSymbol, AsmSequence> calls) {
        this(addresses, calls, Map.of());
    }

    public AsmLinkContracts {
        addresses = Map.copyOf(addresses);
        calls = Map.copyOf(calls);
        symbolicBases = Map.copyOf(symbolicBases);
        if (symbolicBases.values().stream().anyMatch(r -> r.family() != AsmRegisterFamily.GPR
                || r.size() != AsmOperandSize.DWORD || r == AsmRegister.ESP)
                || !Collections.disjoint(addresses.keySet(), symbolicBases.keySet())
                || !Collections.disjoint(calls.keySet(), symbolicBases.keySet()))
            throw new IllegalArgumentException("Expected separate symbolic data and unused 32-bit GPRs");
        if (addresses.values().stream().anyMatch(a -> a < 0 || a > 0xffff_ffffL))
            throw new IllegalArgumentException("Expected unsigned Win32 addresses");
        if (calls.keySet().stream().anyMatch(s -> s.binding() != AsmBinding.EXTERN)
                || !Collections.disjoint(addresses.keySet(), calls.keySet()))
            throw new IllegalArgumentException("Expected separate data and external call symbols");
    }

    private void checkInputs(final AsmInstructionNode n, final AsmTarget target) {
        if (symbolicBases.isEmpty()) return;
        final var effects = AsmEffects.analyze(n, target);
        for (final var r : symbolicBases.values())
            if (effects.reads().stream().anyMatch(r::overlaps) || effects.writes().stream().anyMatch(r::overlaps))
                throw new IllegalArgumentException("Symbolic address register is in use: " + r);
    }

    private long relocate(final AsmSymbol symbol, final long addend, final AsmTarget target) {
        if (target.mode() != AsmMode.BITS32)
            throw new IllegalArgumentException("Expected Win32 DIR32 relocation");
        final var address = addresses.get(symbol);
        if (address == null) throw new IllegalArgumentException("Missing data address for " + symbol.name());
        return (address + addend) & 0xffff_ffffL;
    }

    private AsmOperand resolve(final AsmOperand operand, final AsmInstructionNode n, final AsmTarget target) {
        if (operand instanceof AsmDifference)
            throw new IllegalArgumentException("Unresolved layout-dependent immediate");
        if (operand instanceof AsmMemory m && m.symbol() != null) {
            if (m.subtract() != null || m.addressSizeIn(target.mode()) != AsmAddressSize.BITS32)
                throw new IllegalArgumentException("Unsupported memory relocation");
            final var base = symbolicBases.get(m.symbol());
            if (base != null) {
                if (m.base() == null)
                    return new AsmMemory(m.size(), base, m.index(), m.scale(), m.displacement());
                if (m.index() == null)
                    return new AsmMemory(m.size(), m.base(), base, 1, m.displacement());
                throw new IllegalArgumentException("No free address component for " + m.symbol().name());
            }
            return new AsmMemory(m.size(), m.addressSize(), m.base(), m.index(), m.scale(),
                    relocate(m.symbol(), m.displacement(), target), null);
        }
        if (operand instanceof AsmSymbolReference ref && switch (n.opcode()) {
            case MOV, ADD, ADC, SUB, SBB, AND, OR, XOR, CMP, TEST -> true;
            default -> false;
        }) {
            final var dst = n.operands().getFirst();
            if (!(dst instanceof AsmRegister r && r.size() == AsmOperandSize.DWORD
                    || dst instanceof AsmMemory m && m.size() == AsmOperandSize.DWORD))
                throw new IllegalArgumentException("Expected 32-bit relocation destination");
            return new AsmImmediate(relocate(ref.symbol(), ref.addend(), target));
        }
        return operand;
    }

    List<AsmNode> lower(final AsmProgramNode p) {
        if (!symbolicBases.isEmpty() && p.target().mode() != AsmMode.BITS32)
            throw new IllegalArgumentException("Symbolic data requires Win32");
        final var code = new ArrayList<AsmNode>();
        final var text = p.sections().stream().filter(s -> s.section().flags().contains(AsmSectionFlag.EXECUTE)).toList();
        if (text.size() != 1) throw new IllegalArgumentException("Expected one executable section");
        text.getFirst().accept(new AsmAbstractVisitor<Void, Void>() {
            private void label(final AsmLabelNode label) {
                if (addresses.containsKey(label.symbol()) || symbolicBases.containsKey(label.symbol()))
                    throw new IllegalArgumentException("Code address outside data contract: " + label.symbol().name());
                code.add(label);
            }

            @Override
            protected Void visitNode(final AsmNode node, final Void context) {
                switch (node) {
                    case AsmSectionNode s -> { }
                    case AsmBlockNode b -> { }
                    case AsmFunctionNode f -> label(new AsmLabelNode(f.symbol()));
                    case AsmLabelNode l -> label(l);
                    case AsmInstructionNode n -> {
                        checkInputs(n, p.target());
                        if (n.opcode() == CALL && n.operands().getFirst() instanceof AsmSymbolReference ref
                                && ref.symbol().binding() == AsmBinding.EXTERN) {
                            final var effect = calls.get(ref.symbol());
                            if (ref.addend() != 0 || effect == null || !effect.target().equals(p.target()))
                                throw new IllegalArgumentException("Missing matching call contract for " + ref.symbol().name());
                            effect.code().forEach(op -> checkInputs(op, p.target()));
                            code.addAll(effect.code());
                        } else if (n.opcode() == MOV && n.operands().getFirst() instanceof AsmRegister r
                                && r.size() == AsmOperandSize.DWORD && n.operands().getLast() instanceof AsmSymbolReference ref
                                && symbolicBases.containsKey(ref.symbol())) {
                            code.add(new AsmInstructionNode(LEA, r, new AsmMemory(AsmOperandSize.DWORD,
                                    symbolicBases.get(ref.symbol()), (int) ref.addend())));
                        } else {
                            code.add(n.withOperands(n.operands().stream().map(a -> resolve(a, n, p.target())).toList()));
                        }
                    }
                    default -> throw new IllegalArgumentException("Unsupported executable layout: " + node.getClass().getSimpleName());
                }
                return null;
            }
        }, null);
        return code;
    }
}

package org.dru.agm.asm.instruction;

import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.operand.AsmDifference;
import org.dru.agm.asm.operand.AsmMemory;
import org.dru.agm.asm.x86.*;

import java.util.List;
import java.util.Set;

/** Null feature denotes the base instruction set. */
public record AsmForm(AsmOpcode opcode, Set<AsmMode> modes, AsmFeature feature, List<AsmOperandSpec> operands) {
    public AsmForm {
        modes = Set.copyOf(modes);
        operands = List.copyOf(operands);
    }

    public Set<AsmFeature> requiredFeatures() {
        return switch (opcode) {
            case CVTPS2PI -> Set.of(AsmFeature.MMX, AsmFeature.SSE);
            case PMOVMSKB, CVTPI2PS -> operands.getLast().kind() == AsmOperandSpec.Kind.MM
                    ? Set.of(AsmFeature.MMX, AsmFeature.SSE) : Set.of(feature);
            case FISTTP -> Set.of(AsmFeature.X87, AsmFeature.SSE3);
            case FCMOVB, FCMOVNB, FCMOVBE, FCMOVE, FCMOVNBE, FCMOVNE, FCMOVNU, FCMOVU -> Set.of(AsmFeature.X87, AsmFeature.CMOV);
            default -> feature == null ? Set.of() : Set.of(feature);
        };
    }

    public boolean matches(final AsmInstructionNode node, final AsmTarget target) {
        if (opcode != node.opcode() || operands.size() != node.operands().size()
                || !modes.contains(target.mode()))
            return false;
        if (node.encoding().addressPrefix() && (!opcode.implicitAddress() || opcode == AsmOpcode.MOVSD && !operands.isEmpty()
                || !target.mode().supportsAddressSize(node.implicitAddressSizeIn(target.mode()))))
            return false;
        for (final var required : requiredFeatures())
            if (!target.supports(required)) return false;
        boolean rex = false;
        boolean highByte = false;
        for (int i = 0; i < operands.size(); i++) {
            final var operand = node.operands().get(i);
            if (operand instanceof AsmDifference && switch (opcode) {
                case MOV, ADD, ADC, SUB, SBB, AND, OR, XOR, CMP, TEST -> false;
                default -> true;
            })
                return false;
            if (!operands.get(i).matches(operand))
                return false;
            if (operand instanceof AsmRegister r) {
                if (!r.availableIn(target))
                    return false;
                rex |= r.requiresRex() || r.family() == AsmRegisterFamily.GPR && r.size() == AsmOperandSize.QWORD;
                highByte |= r.forbidsRex();
            } else if (operand instanceof AsmMemory m) {
                if (!m.availableIn(target))
                    return false;
                rex |= m.requiresRex();
            }
        }
        return !(rex && highByte);
    }
}

package org.dru.agm.asm.ast;

import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.operand.AsmOperand;

import java.util.List;
import java.util.Objects;

public final class AsmInstructionNode extends AsmNode {
    private final AsmOpcode opcode;
    private final List<AsmOperand> operands;

    public AsmInstructionNode(final AsmOpcode opcode, final List<? extends AsmOperand> operands) {
        this.opcode = Objects.requireNonNull(opcode, "opcode");
        this.operands = List.copyOf(operands);
    }

    public AsmInstructionNode(final AsmOpcode opcode, final AsmOperand... operands) {
        this(opcode, List.of(operands));
    }

    public AsmOpcode opcode() {
        return opcode;
    }

    public List<AsmOperand> operands() {
        return operands;
    }

    public AsmInstructionNode withOperands(final List<? extends AsmOperand> replacements) {
        return operands.equals(replacements) ? this : new AsmInstructionNode(opcode, replacements);
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitInstructionNode(this, context);
    }
}

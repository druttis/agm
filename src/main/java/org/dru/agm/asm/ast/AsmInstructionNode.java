package org.dru.agm.asm.ast;

import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.operand.AsmOperand;
import org.dru.agm.asm.operand.AsmSymbolReference;
import org.dru.agm.asm.x86.AsmRegister;

import java.util.List;
import java.util.Objects;

public final class AsmInstructionNode extends AsmNode {
    public enum Encoding { DEFAULT, IMPLICIT_TOP, SHORT }

    private final Encoding encoding;
    private final AsmOpcode opcode;
    private final List<AsmOperand> operands;

    public AsmInstructionNode(final AsmOpcode opcode, final List<? extends AsmOperand> operands) {
        this(opcode, operands, Encoding.DEFAULT);
    }

    public AsmInstructionNode(final AsmOpcode opcode, final List<? extends AsmOperand> operands,
                              final Encoding encoding) {
        this.encoding = Objects.requireNonNull(encoding);
        this.opcode = Objects.requireNonNull(opcode, "opcode");
        this.operands = List.copyOf(operands);
        if (encoding == Encoding.SHORT && (!opcode.name().startsWith("J") || operands.size() != 1
                || !(operands.getFirst() instanceof AsmSymbolReference)))
            throw new IllegalArgumentException("Expected direct short jump");
        if (encoding == Encoding.IMPLICIT_TOP) {
            switch (opcode) {
                case FADD, FSUB, FSUBR, FDIV, FDIVR, FMUL -> {
                    if (operands.size() != 2 || operands.getFirst() != AsmRegister.ST0)
                        throw new IllegalArgumentException("Expected implicit ST0 destination");
                }
                default -> throw new IllegalArgumentException("Unsupported implicit destination");
            }
        }
    }

    public AsmInstructionNode(final AsmOpcode opcode, final AsmOperand... operands) {
        this(opcode, List.of(operands));
    }

    public Encoding encoding() {
        return encoding;
    }

    public AsmOpcode opcode() {
        return opcode;
    }

    public List<AsmOperand> operands() {
        return operands;
    }

    public AsmInstructionNode withOperands(final List<? extends AsmOperand> replacements) {
        return operands.equals(replacements) ? this : new AsmInstructionNode(opcode, replacements, encoding);
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitInstructionNode(this, context);
    }
}

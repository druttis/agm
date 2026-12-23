package org.dru.agm.asm.ast;

import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.operand.AsmImmediate;
import org.dru.agm.asm.operand.AsmOperand;
import org.dru.agm.asm.operand.AsmSymbolReference;
import org.dru.agm.asm.x86.*;

import java.util.List;
import java.util.Objects;

public final class AsmInstructionNode extends AsmNode {
    public enum Encoding {
        DEFAULT, IMPLICIT_TOP, SHORT, NEAR, SIGNED_BYTE, A16, A32, A64;

        public static Encoding address(final AsmAddressSize size) {
            return switch (size) {
                case BITS16 -> A16;
                case BITS32 -> A32;
                case BITS64 -> A64;
            };
        }

        public boolean addressPrefix() {
            return this == A16 || this == A32 || this == A64;
        }
    }

    /** Explicit memory operands carry their address size in AsmMemory. */
    public AsmAddressSize implicitAddressSizeIn(final AsmMode mode) {
        return switch (encoding) {
            case A16 -> AsmAddressSize.BITS16;
            case A32 -> AsmAddressSize.BITS32;
            case A64 -> AsmAddressSize.BITS64;
            default -> mode.defaultAddressSize();
        };
    }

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
        if ((encoding == Encoding.SHORT || encoding == Encoding.NEAR) && (!opcode.name().startsWith("J") || operands.size() != 1
                || !(operands.getFirst() instanceof AsmSymbolReference)))
            throw new IllegalArgumentException("Expected direct jump");
        if (encoding == Encoding.SIGNED_BYTE && (operands.size() != 2
                || !(operands.getFirst() instanceof AsmRegister r) || r.size() == AsmOperandSize.BYTE
                || !(operands.getLast() instanceof AsmImmediate i)
                || i.value() != (byte) i.value() || switch (opcode) {
                    case ADD, ADC, SUB, SBB, AND, OR, XOR, CMP -> false;
                    default -> true;
                })) throw new IllegalArgumentException("Invalid signed byte immediate");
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

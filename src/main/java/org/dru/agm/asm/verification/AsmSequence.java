package org.dru.agm.asm.verification;

import org.dru.agm.asm.module.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Straight-line integer instructions and flat memory without relocations. */
public record AsmSequence(AsmTarget target, List<AsmInstructionNode> code) {
    public AsmSequence {
        Objects.requireNonNull(target);
        code = List.copyOf(code);
        for (final var n : code) {
            AsmInstructions.resolve(n, target);
            switch (n.opcode()) {
                case IMUL -> {
                    if (n.operands().size() != 3 || !(n.operands().get(1) instanceof AsmRegister))
                        throw new IllegalArgumentException("Expected IMUL register, register, immediate");
                }
                case NOP, CLD, STD, MOV, LEA, PUSH, POP, NOT, NEG, INC, DEC, ADD, SUB, AND, OR, XOR, CMP, TEST -> { }
                default -> throw new IllegalArgumentException("Unsupported opcode " + n.opcode());
            }
            for (final var a : n.operands()) {
                if (a instanceof AsmMemory m && m.symbol() == null && m.base() != AsmRegister.RIP
                        && (n.opcode() == MOV || n.opcode() == LEA || n.opcode() == PUSH || n.opcode() == POP))
                    continue;
                if (!(a instanceof AsmImmediate) && !(a instanceof AsmRegister r && r.family() == AsmRegisterFamily.GPR))
                    throw new IllegalArgumentException("Unsupported verification operand: " + a);
            }
        }
    }

    AsmRegister stackPointer() {
        return switch (target.mode()) {
            case BITS16 -> AsmRegister.SP;
            case BITS32 -> AsmRegister.ESP;
            case BITS64 -> AsmRegister.RSP;
        };
    }

    int stackBytes(final AsmOperand operand) {
        return switch (operand) {
            case AsmRegister r -> r.size().bytes();
            case AsmMemory m -> m.size().bytes();
            default -> stackPointer().size().bytes();
        };
    }

    public AsmProgramNode program() {
        return new AsmProgramNode(target, new AsmSymbolTable(List.of(), List.of()),
                List.of(new AsmSectionNode(AsmSection.TEXT, code)));
    }

    public static AsmSequence from(final AsmProgramNode program) {
        if (program.sections().size() != 1 || !program.sections().getFirst().section().equals(AsmSection.TEXT)
                || !program.symbols().symbols().isEmpty())
            throw new IllegalArgumentException("Expected anonymous text sequence");
        final var nodes = program.sections().getFirst().children();
        if (!nodes.stream().allMatch(AsmInstructionNode.class::isInstance))
            throw new IllegalArgumentException("Expected flat instruction sequence");
        return new AsmSequence(program.target(), nodes.stream().map(AsmInstructionNode.class::cast).toList());
    }

    public static AsmSequence random(final AsmTarget target, final long seed, final int length) {
        if (length < 0)
            throw new IllegalArgumentException("Negative sequence length");
        final var rng = new Random(seed);
        final var result = new ArrayList<AsmInstructionNode>();
        final var ops = List.of(MOV, ADD, SUB, XOR, AND, OR, NOT, NEG, INC, DEC, CMP, TEST);
        final var regs = Arrays.stream(AsmRegister.values()).filter(r -> r.family() == AsmRegisterFamily.GPR
                && r.index() < 4 && r.availableIn(target)).toList();
        for (int i = 0; i < length; i++) {
            final var op = ops.get(rng.nextInt(ops.size()));
            final var dst = regs.get(rng.nextInt(regs.size()));
            final var sources = regs.stream().filter(r -> r.size() == dst.size()).toList();
            result.add(switch (op) {
                case NOT, NEG, INC, DEC -> new AsmInstructionNode(op, dst);
                default -> new AsmInstructionNode(op, dst, rng.nextBoolean()
                        ? sources.get(rng.nextInt(sources.size())) : new AsmImmediate(rng.nextInt(256) - 128));
            });
        }
        return new AsmSequence(target, result);
    }
}

package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;
import java.util.function.*;

import static org.dru.agm.asm.instruction.AsmEffects.Flag.*;

/** Flat text fragment. Named labels stop execution before the next instruction. */
public final class AsmFlow {
    public record Limits(int steps, int paths) {
        public Limits {
            if (steps < 0 || paths < 1)
                throw new IllegalArgumentException("Invalid execution limits");
        }
    }

    record Step(AsmOpcode opcode, AsmSequence operation, int destination, Set<Flag> reads) {}

    private final AsmTarget target;
    private final List<Step> code;
    private final Map<Integer, String> exits;

    public AsmFlow(final AsmProgramNode program) {
        this(program, Map.of());
    }

    public AsmFlow(final AsmProgramNode program, final Map<AsmSymbol, String> names) {
        target = program.target();
        if (program.sections().size() != 1 || !program.sections().getFirst().section().equals(AsmSection.TEXT))
            throw new IllegalArgumentException("Expected one text section");
        final var labels = new HashMap<AsmSymbol, Integer>();
        final var instructions = new ArrayList<AsmInstructionNode>();
        for (final var node : program.sections().getFirst().children()) {
            if (node instanceof AsmInstructionNode n)
                instructions.add(n);
            else if (!(node instanceof AsmLabelNode l) || l.position() != null
                    || labels.put(l.symbol(), instructions.size()) != null)
                throw new IllegalArgumentException("Expected flat code with unique labels");
        }
        final var stops = new HashMap<Integer, String>();
        names.forEach((label, name) -> {
            if (!labels.containsKey(label) || name.isBlank() || name.startsWith("#")
                    || stops.put(labels.get(label), name) != null)
                throw new IllegalArgumentException("Invalid exit " + label);
        });
        exits = Map.copyOf(stops);
        code = instructions.stream().map(n -> {
            AsmInstructions.resolve(n, target);
            return switch (n.opcode()) {
                case RET -> {
                    if (!n.operands().isEmpty())
                        throw new IllegalArgumentException("Expected plain RET");
                    yield new Step(n.opcode(), null, -1, Set.of());
                }
                case JMP, JE, JNE, JZ, JNZ, JA, JAE, JB, JBE, JG, JGE, JL, JLE,
                     JO, JNO, JS, JNS, JP, JNP, JC, JNC -> {
                    if (!(n.operands().getFirst() instanceof AsmSymbolReference ref)
                            || ref.addend() != 0 || !labels.containsKey(ref.symbol()))
                        throw new IllegalArgumentException("Expected direct jump to a defined label");
                    yield new Step(n.opcode(), null, labels.get(ref.symbol()),
                            AsmEffects.analyze(n, target).flagsRead());
                }
                default -> new Step(n.opcode(), new AsmSequence(target, List.of(n)), -1, Set.of());
            };
        }).toList();
    }

    AsmSequence entry() {
        return new AsmSequence(target, List.of());
    }

    String exit(final int pc) {
        return exits.getOrDefault(pc, pc == code.size() ? "#end" : null);
    }

    Step step(final int pc) {
        return code.get(pc);
    }

    static <T> T condition(final AsmOpcode op, final Map<Flag, T> flags, final UnaryOperator<T> not,
                           final BinaryOperator<T> or, final BinaryOperator<T> xor) {
        final var z = flags.get(ZF);
        final var c = flags.get(CF);
        final var s = flags.get(SF);
        final var o = flags.get(OF);
        return switch (op) {
            case JE, JZ -> z;
            case JNE, JNZ -> not.apply(z);
            case JC, JB -> c;
            case JNC, JAE -> not.apply(c);
            case JA -> not.apply(or.apply(c, z));
            case JBE -> or.apply(c, z);
            case JL -> xor.apply(s, o);
            case JGE -> not.apply(xor.apply(s, o));
            case JLE -> or.apply(z, xor.apply(s, o));
            case JG -> not.apply(or.apply(z, xor.apply(s, o)));
            case JS -> s;
            case JNS -> not.apply(s);
            case JO -> o;
            case JNO -> not.apply(o);
            case JP -> flags.get(PF);
            case JNP -> not.apply(flags.get(PF));
            default -> throw new IllegalArgumentException("Expected conditional jump");
        };
    }
}

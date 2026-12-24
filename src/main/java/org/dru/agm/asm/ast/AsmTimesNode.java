package org.dru.agm.asm.ast;

import org.dru.agm.asm.module.AsmSymbol;
import org.dru.agm.asm.x86.AsmOperandSize;

import java.util.*;

/** Position-dependent byte padding. NASM evaluates the count after instruction layout. */
public final class AsmTimesNode extends AsmNode {
    public sealed interface Part permits Literal, Reference {}

    public record Literal(String text) implements Part {
        private static final Set<String> TOKENS = Set.of("$", "$$", "(", ")", "+", "-", "*", "/", "&",
                "|", "^", "~", "<<", ">>");
        public Literal {
            if (!TOKENS.contains(text) && !text.matches("(?i)([0-9][0-9_]*|0x[0-9a-f_]+)"))
                throw new IllegalArgumentException("Unsupported TIMES token: " + text);
        }
    }

    public record Reference(AsmSymbol symbol) implements Part {
        public Reference { Objects.requireNonNull(symbol); }
    }

    private final List<Part> count;
    private final AsmDataNode unit;

    public AsmTimesNode(final List<Part> count, final AsmDataNode unit) {
        this.count = List.copyOf(count);
        this.unit = unit;
        if (unit.size() != AsmOperandSize.BYTE || !unit.references().isEmpty()
                || this.count.stream().noneMatch(p -> p instanceof Literal l && l.text().startsWith("$")))
            throw new IllegalArgumentException("Expected position-dependent TIMES DB");
        int depth = 0;
        boolean operand = true;
        for (final var part : this.count) {
            final var token = part instanceof Literal literal ? literal.text() : "$";
            if (operand) {
                if (token.equals("(")) depth++;
                else if (token.startsWith("$") || Character.isDigit(token.charAt(0))) operand = false;
                else if (!Set.of("+", "-", "~").contains(token))
                    throw new IllegalArgumentException("Expected TIMES operand");
            } else if (token.equals(")")) {
                if (--depth < 0) throw new IllegalArgumentException("Unmatched TIMES parenthesis");
            } else {
                if (!Literal.TOKENS.contains(token) || Set.of("(", "~", "$", "$$").contains(token))
                    throw new IllegalArgumentException("Expected TIMES operator");
                operand = true;
            }
        }
        if (depth != 0 || operand) throw new IllegalArgumentException("Incomplete TIMES expression");
    }

    public List<Part> count() { return count; }
    public AsmDataNode unit() { return unit; }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitTimesNode(this, context);
    }
}

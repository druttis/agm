package org.dru.agm.asm.source;

import java.util.*;

/** Integer-only NASM expressions. Arithmetic wraps at 64 bits. */
final class AsmPreprocessorExpression {
    private final List<String> tokens;
    private final int depthLimit;
    private int index;

    AsmPreprocessorExpression(final List<String> tokens, final int depthLimit) {
        this.tokens = tokens;
        this.depthLimit = depthLimit;
    }

    long evaluate() {
        final long value = expression(0, 0);
        if (index != tokens.size())
            throw new IllegalArgumentException("Unexpected token " + tokens.get(index));
        return value;
    }

    private String next() {
        if (index >= tokens.size())
            throw new IllegalArgumentException("Incomplete expression");
        return tokens.get(index++);
    }

    private void expect(final String token) {
        if (!next().equals(token))
            throw new IllegalArgumentException("Expected " + token);
    }

    private long expression(final int minimum, final int depth) {
        if (depth > depthLimit)
            throw new IllegalStateException("Expression nesting limit exceeded");
        final var first = next();
        long left = switch (first) {
            case "(" -> {
                final long inner = expression(0, depth + 1);
                expect(")");
                yield inner;
            }
            case "+" -> expression(11, depth + 1);
            case "-" -> -expression(11, depth + 1);
            case "~" -> ~expression(11, depth + 1);
            case "!" -> expression(11, depth + 1) == 0 ? 1 : 0;
            default -> number(first);
        };
        while (index < tokens.size()) {
            final var op = tokens.get(index);
            final int precedence = switch (op) {
                case "?" -> 0;
                case "||" -> 1;
                case "^^" -> 2;
                case "&&" -> 3;
                case "=", "==", "!=", "<>", "<", ">", "<=", ">=", "<=>" -> 4;
                case "|" -> 5;
                case "^" -> 6;
                case "&" -> 7;
                case "<<", ">>", "<<<", ">>>" -> 8;
                case "+", "-" -> 9;
                case "*", "/", "//", "%", "%%" -> 10;
                default -> -1;
            };
            if (precedence < minimum)
                break;
            index++;
            if (op.equals("?")) {
                final long yes = expression(0, depth + 1);
                expect(":");
                final long no = expression(0, depth + 1);
                left = left != 0 ? yes : no;
            } else {
                left = binary(op, left, expression(precedence + 1, depth + 1));
            }
        }
        return left;
    }

    private static long binary(final String op, final long a, final long b) {
        return switch (op) {
            case "+" -> a + b;
            case "-" -> a - b;
            case "*" -> a * b;
            case "/" -> Long.divideUnsigned(a, b);
            case "//" -> a / b;
            case "%" -> Long.remainderUnsigned(a, b);
            case "%%" -> a % b;
            case "<<", "<<<" -> a << b;
            case ">>" -> a >>> b;
            case ">>>" -> a >> b;
            case "&" -> a & b;
            case "|" -> a | b;
            case "^" -> a ^ b;
            case "=", "==" -> a == b ? 1 : 0;
            case "!=", "<>" -> a != b ? 1 : 0;
            case "<" -> a < b ? 1 : 0;
            case ">" -> a > b ? 1 : 0;
            case "<=" -> a <= b ? 1 : 0;
            case ">=" -> a >= b ? 1 : 0;
            case "<=>" -> Long.compare(a, b);
            case "&&" -> a != 0 && b != 0 ? 1 : 0;
            case "||" -> a != 0 || b != 0 ? 1 : 0;
            case "^^" -> (a != 0) != (b != 0) ? 1 : 0;
            default -> throw new AssertionError(op);
        };
    }

    private static int radix(final char c) {
        return switch (c) {
            case 'x', 'h' -> 16;
            case 'o', 'q' -> 8;
            case 'b', 'y' -> 2;
            case 't', 'd' -> 10;
            default -> 0;
        };
    }

    private static long number(final String token) {
        if ((token.startsWith("'") || token.startsWith("\"")) && token.length() >= 2
                && token.charAt(token.length() - 1) == token.charAt(0)) {
            long value = 0;
            for (int i = token.length() - 2; i > 0; i--) {
                if (i > 8 || token.charAt(i) > 127)
                    throw new UnsupportedOperationException("Expected up to eight ASCII characters");
                value = value << 8 | token.charAt(i);
            }
            return value;
        }
        if (token.isEmpty() || !Character.isDigit(token.charAt(0)) && !token.startsWith("$"))
            throw new UnsupportedOperationException("Expected integer constant, got " + token);
        var digits = token.toLowerCase(Locale.ROOT).replace("_", "");
        int base = 10;
        if (digits.equals("$") || digits.equals("$$"))
            throw new IllegalArgumentException("Position requires a section-relative expression");
        if (digits.startsWith("$")) {
            base = 16;
            digits = digits.substring(1);
        } else if (digits.length() > 2 && digits.startsWith("0") && radix(digits.charAt(1)) != 0
                && radix(digits.charAt(1)) >= radix(digits.charAt(digits.length() - 1))) {
            base = radix(digits.charAt(1));
            digits = digits.substring(2);
        } else if (digits.length() > 1 && radix(digits.charAt(digits.length() - 1)) != 0) {
            base = radix(digits.charAt(digits.length() - 1));
            digits = digits.substring(0, digits.length() - 1);
        }
        return Long.parseUnsignedLong(digits, base);
    }
}

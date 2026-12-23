package org.dru.agm.asm.source;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.source.AsmExpansion.Token;
import org.dru.agm.asm.x86.*;

import java.io.ByteArrayOutputStream;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.util.*;

import static org.dru.agm.asm.source.AsmSourceToken.Kind.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;

record AsmNasmOperands(AsmTarget target, Map<String, AsmSymbol> symbols, String scope, boolean relative) {
    private static final Map<String, AsmOperandSize> WIDTHS = Map.of(
            "b", BYTE, "w", WORD, "d", DWORD, "q", QWORD, "t", TWORD, "o", OWORD);

    static boolean mnemonic(final String word) {
        return Arrays.stream(AsmOpcode.values()).anyMatch(op -> op.name().equalsIgnoreCase(word));
    }

    static AsmOperandSize width(final String word) {
        return WIDTHS.get(word.substring(word.length() - 1));
    }

    static boolean storage(final String word) {
        return word.matches("(?i)(d|res)[bwdqto]");
    }

    static long number(final List<Token> tokens) {
        return new AsmPreprocessorExpression(tokens.stream().map(Token::value).toList(), 64).evaluate();
    }

    private static String lower(final Token token) {
        return token.value().toLowerCase(Locale.ROOT);
    }

    AsmNode statement(final List<Token> tokens, final AsmSection section) {
        final var head = lower(tokens.getFirst());
        final var args = tokens.subList(1, tokens.size());
        if (storage(head)) {
            final var width = width(head);
            if (head.startsWith("res")) {
                final long count = number(args);
                Math.multiplyExact(count, width.bytes());
                return new AsmReserveNode(width, count);
            }
            final var parts = AsmMacroArguments.split(args);
            return data(width, parts.size() > 1 && parts.getLast().isEmpty()
                    ? parts.subList(0, parts.size() - 1) : parts);
        }
        if (head.equals("align") || head.equals("alignb")) {
            final var parts = AsmMacroArguments.split(args);
            final boolean bss = section.flags().contains(AsmSectionFlag.UNINITIALIZED);
            if (bss != head.equals("alignb") || parts.isEmpty() || parts.size() > (bss ? 1 : 2))
                throw new IllegalArgumentException("Invalid alignment directive");
            Integer fill = null;
            if (parts.size() == 2) {
                final var pad = parts.getLast();
                if (pad.isEmpty() || !lower(pad.getFirst()).equals("db"))
                    throw new IllegalArgumentException("Expected DB fill");
                fill = Math.toIntExact(number(pad.subList(1, pad.size())));
            } else if (!bss && !section.flags().contains(AsmSectionFlag.EXECUTE))
                fill = 0x90;
            return new AsmAlignNode(Math.toIntExact(number(parts.getFirst())), fill);
        }
        if (head.matches("a(16|32|64)") && !args.isEmpty())
            return instruction(args, AsmAddressSize.valueOf("BITS" + head.substring(1)));
        if (head.equals("rep") && args.size() == 2 && lower(args.getFirst()).matches("a(16|32|64)"))
            return instruction(List.of(tokens.getFirst(), args.getLast()),
                    AsmAddressSize.valueOf("BITS" + lower(args.getFirst()).substring(1)));
        return instruction(tokens, null);
    }

    private AsmDataNode data(final AsmOperandSize size, final List<List<Token>> parts) {
        final var bytes = new ByteArrayOutputStream();
        final var references = new HashMap<Integer, AsmSymbolReference>();
        for (final var part : parts) {
            if (part.size() == 1 && part.getFirst().kind() == STRING) {
                final var text = part.getFirst().value();
                if (text.charAt(0) == 96) throw new IllegalArgumentException("Unsupported escaped string");
                try {
                    final var encoded = part.getFirst().charset().newEncoder()
                            .encode(CharBuffer.wrap(text, 1, text.length() - 1));
                    while (encoded.hasRemaining()) bytes.write(encoded.get());
                } catch (final CharacterCodingException e) {
                    throw new IllegalArgumentException("Unencodable data string", e);
                }
                while (bytes.size() % size.bytes() != 0) bytes.write(0);
                continue;
            }
            final var literal = String.join("", part.stream().map(Token::value).toList());
            final var value = size == DWORD && literal.matches("[+-]?[0-9]+[.][0-9]+([eE][+-]?[0-9]+)?")
                    ? new AsmImmediate(Float.floatToRawIntBits(Float.parseFloat(literal))) : scalar(part);
            if (value instanceof AsmSymbolReference ref)
                references.put(bytes.size() / size.bytes(), ref);
            long bits = value instanceof AsmImmediate imm ? imm.value() : 0;
            for (int i = 0; i < size.bytes(); i++) {
                bytes.write((int) bits);
                bits >>= 8;
            }
        }
        return new AsmDataNode(size, bytes.toByteArray(), references);
    }

    private static <E extends Enum<E>> E lookup(final Class<E> type, final Token token) {
        try {
            return Enum.valueOf(type, token.value().toUpperCase(Locale.ROOT));
        } catch (final IllegalArgumentException ignored) {
            return null;
        }
    }

    private AsmInstructionNode instruction(final List<Token> tokens, final AsmAddressSize address) {
        if (tokens.size() == 2 && lower(tokens.getFirst()).equals("rep") && lower(tokens.getLast()).equals("stosd")) {
            final var repeat = new AsmInstructionNode(AsmOpcode.REP_STOSD, List.of(),
                    address == null ? AsmInstructionNode.Encoding.DEFAULT : AsmInstructionNode.Encoding.address(address));
            AsmInstructions.resolve(repeat, target);
            return repeat;
        }
        final var opcode = switch (lower(tokens.getFirst())) {
            case "loopz" -> AsmOpcode.LOOPE;
            case "loopnz" -> AsmOpcode.LOOPNE;
            default -> AsmOpcode.valueOf(tokens.getFirst().value().toUpperCase(Locale.ROOT));
        };
        final var operands = new ArrayList<AsmOperand>();
        var encoding = AsmInstructionNode.Encoding.DEFAULT;
        int inferred = -1;
        boolean memory = false;
        for (final var arg : AsmMacroArguments.split(tokens.subList(1, tokens.size()))) {
            if (arg.isEmpty()) throw new IllegalArgumentException("Empty operand");
            final var size = lookup(AsmOperandSize.class, arg.getFirst());
            final int start = size == null ? 0 : 1;
            if (arg.size() > start && arg.get(start).value().equals("[")) {
                if (memory || !arg.getLast().value().equals("]") || arg.size() <= start + 2)
                    throw new IllegalArgumentException("Invalid memory operand");
                memory = true;
                if (size == null) inferred = operands.size();
                operands.add(memory(arg.subList(start + 1, arg.size() - 1), size == null ? BYTE : size, address));
            } else {
                if (size != null) {
                    if (operands.isEmpty() || !(operands.getFirst() instanceof AsmRegister dest) || dest.size() != size)
                        throw new IllegalArgumentException("Unsupported forced operand width");
                    operands.add(new AsmImmediate(number(arg.subList(1, arg.size()))));
                    continue;
                }
                if (opcode.name().startsWith("J") && lower(arg.getFirst()).equals("short") && arg.size() == 2) {
                    encoding = AsmInstructionNode.Encoding.SHORT;
                    operands.add(new AsmSymbolReference(symbol(arg.getLast()), 0));
                    continue;
                }
                final var register = arg.size() == 1 ? lookup(AsmRegister.class, arg.getFirst()) : null;
                operands.add(register == null ? scalar(arg) : register);
            }
        }
        if (opcode == AsmOpcode.FXCH && operands.isEmpty()) operands.add(ST1);
        if (operands.size() == 1 && operands.getFirst() instanceof AsmRegister reg && reg.name().startsWith("ST")) {
            switch (opcode) {
                case FUCOMI, FUCOMIP -> operands.addFirst(ST0);
                case FADD, FSUB, FSUBR, FDIV, FDIVR, FMUL -> {
                    encoding = AsmInstructionNode.Encoding.IMPLICIT_TOP;
                    operands.addFirst(ST0);
                }
                case FADDP, FSUBP, FSUBRP, FDIVP, FDIVRP, FMULP -> operands.add(ST0);
                default -> { }
            }
        }
        if (!memory && address != null) encoding = AsmInstructionNode.Encoding.address(address);
        if (inferred >= 0) infer(opcode, operands, inferred);
        final var node = new AsmInstructionNode(opcode, operands, encoding);
        AsmInstructions.resolve(node, target);
        return node;
    }

    private void infer(final AsmOpcode opcode, final List<AsmOperand> operands, final int position) {
        final var m = (AsmMemory) operands.get(position);
        final var required = switch (opcode) {
            case LEA -> operands.getFirst() instanceof AsmRegister r ? r.size() : null;
            case CALL, JMP, PUSH, POP -> target.mode() == AsmMode.BITS64 ? QWORD : target.mode().defaultOperandSize();
            default -> null;
        };
        AsmMemory match = null;
        for (final var width : AsmOperandSize.values()) {
            if (required != null && width != required) continue;
            final var candidate = new AsmMemory(width, m.addressSize(), m.base(), m.index(), m.scale(),
                    m.displacement(), m.symbol());
            operands.set(position, candidate);
            final var node = new AsmInstructionNode(opcode, operands);
            if (AsmInstructions.forms(opcode).stream().anyMatch(form -> form.matches(node, target))) {
                if (match != null) throw new IllegalArgumentException("Ambiguous memory width");
                match = candidate;
            }
        }
        if (match == null) throw new IllegalArgumentException("No matching memory form for " + opcode);
        operands.set(position, match);
    }

    private AsmSymbol symbol(final Token token) {
        final var name = AsmNasmParser.canonical(token.value(), scope);
        final var result = symbols.get(name);
        if (result == null) throw new IllegalArgumentException("Undefined symbol " + name);
        return result;
    }

    private AsmOperand scalar(final List<Token> tokens) {
        if (tokens.stream().noneMatch(t -> t.kind() == IDENTIFIER))
            return new AsmImmediate(number(tokens));
        final var linear = linear(tokens);
        if (linear.base != null || linear.index != null || linear.symbol == null)
            throw new IllegalArgumentException("Expected symbol and constant");
        return new AsmSymbolReference(linear.symbol, linear.offset);
    }

    private AsmMemory memory(final List<Token> tokens, final AsmOperandSize size, final AsmAddressSize address) {
        final var prefix = lower(tokens.getFirst());
        final boolean rel = prefix.equals("rel");
        final boolean abs = prefix.equals("abs");
        final var terms = linear(tokens.subList(rel || abs ? 1 : 0, tokens.size()));
        final boolean rip = terms.symbol != null && terms.base == null && terms.index == null
                && target.mode() == AsmMode.BITS64 && (rel || relative && !abs);
        if (rel && !rip || terms.base == RIP || terms.index == RIP)
            throw new IllegalArgumentException("Expected REL symbol in 64-bit mode");
        return new AsmMemory(size, address, rip ? RIP : terms.base, terms.index, terms.scale, terms.offset, terms.symbol);
    }

    private static final class Terms {
        private AsmSymbol symbol;
        private AsmRegister base, index;
        private int scale = 1;
        private long offset;

        private void add(final AsmRegister register, final int factor) {
            if (factor == 1 && base == null)
                base = register;
            else if (index == null) {
                if (factor == 1 && (register == RSP || register == ESP)) {
                    index = base;
                    base = register;
                } else {
                    index = register;
                    scale = factor;
                }
            } else throw new IllegalArgumentException("Too many address registers");
        }
    }

    private static final Set<String> LOW_PRECEDENCE = Set.of("<<", ">>", "<<<", ">>>", "&", "|", "^",
            "=", "==", "!=", "<>", "<", ">", "<=", ">=", "<=>", "&&", "||", "^^", "?");

    private Terms linear(final List<Token> tokens) {
        final var terms = new Terms();
        if (tokens.isEmpty()) throw new IllegalArgumentException("Empty expression");
        if (tokens.stream().noneMatch(t -> t.kind() == IDENTIFIER)) {
            terms.offset = number(tokens);
            return terms;
        }
        int depth = 0;
        int start = 0;
        for (int i = 0; i <= tokens.size(); i++) {
            final var word = i == tokens.size() ? "" : tokens.get(i).value();
            if (word.equals("(")) depth++;
            if (word.equals(")")) depth--;
            if (i < tokens.size() && (depth != 0 || i == start || !word.equals("+") && !word.equals("-"))) {
                if (depth == 0 && LOW_PRECEDENCE.contains(word))
                    throw new IllegalArgumentException("Parenthesize constant subexpressions");
                continue;
            }
            final var sign = tokens.get(start).value();
            final boolean minus = sign.equals("-");
            final var part = tokens.subList(start + (minus || sign.equals("+") ? 1 : 0), i);
            start = i;
            if (part.isEmpty()) throw new IllegalArgumentException("Missing term");
            if (part.stream().noneMatch(t -> t.kind() == IDENTIFIER)) {
                final long value = number(part);
                terms.offset += minus ? -value : value;
                continue;
            }
            if (minus) throw new IllegalArgumentException("Negative register or symbol");
            final var first = lookup(AsmRegister.class, part.getFirst());
            final var last = lookup(AsmRegister.class, part.getLast());
            if (part.size() == 1 && first != null)
                terms.add(first, 1);
            else if (part.size() == 1 && terms.symbol == null)
                terms.symbol = symbol(part.getFirst());
            else if (part.size() >= 3 && first != null && part.get(1).value().equals("*")
                    && (part.size() == 3 || part.get(2).value().equals("(") && AsmMacroArguments.closing(part, 2) == part.size() - 1))
                terms.add(first, Math.toIntExact(number(part.subList(2, part.size()))));
            else if (part.size() >= 3 && last != null && part.get(part.size() - 2).value().equals("*"))
                terms.add(last, Math.toIntExact(number(part.subList(0, part.size() - 2))));
            else throw new IllegalArgumentException("Unsupported address or symbol expression");
        }
        return terms;
    }
}

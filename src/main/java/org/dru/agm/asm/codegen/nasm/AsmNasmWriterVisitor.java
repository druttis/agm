package org.dru.agm.asm.codegen.nasm;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmOpcode;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.x86.*;

import java.util.HexFormat;
import java.util.Locale;
import java.util.StringJoiner;
import java.util.regex.Pattern;

import static org.dru.agm.asm.module.AsmSectionFlag.*;
import static org.dru.agm.asm.x86.AsmRegister.RIP;

/** Emits one validated NASM source file. Export names belong to the linker. */
public final class AsmNasmWriterVisitor extends AsmAbstractVisitor<Void, Void> {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_?.][a-zA-Z0-9_.$#@~?]{0,4093}");
    private static final Pattern SECTION = Pattern.compile("[a-zA-Z_.][a-zA-Z0-9_.$]*");
    private static final HexFormat HEX = HexFormat.of();
    private final StringBuilder output = new StringBuilder();
    private final AsmNasmFormat format;
    private final AsmMode mode;
    private AsmSection section;
    private int nextLabel;

    private AsmNasmWriterVisitor(final AsmNasmFormat format, final AsmMode mode) {
        this.format = format;
        this.mode = mode;
    }

    public static String generate(final AsmProgramNode program, final AsmNasmFormat format) {
        AsmValidationVisitor.validate(program);
        final var mode = program.target().mode();
        if (!format.supports(mode))
            throw new IllegalArgumentException(format + " cannot encode " + mode);
        final var writer = new AsmNasmWriterVisitor(format, mode);
        program.accept(writer, null);
        return writer.output.toString();
    }

    /** Render one already validated instruction for a source edit. */
    public static String instruction(final AsmInstructionNode node, final AsmMode mode) {
        final var writer = new AsmNasmWriterVisitor(AsmNasmFormat.BIN, mode);
        writer.visitInstructionNode(node, null);
        return writer.output.toString().strip();
    }

    private static String lower(final Enum<?> token) {
        return token.name().toLowerCase(Locale.ROOT);
    }

    private static String name(final AsmSymbol symbol) {
        final var id = symbol.name();
        if (id.startsWith("..@") && IDENTIFIER.matcher(id).matches()) return id;
        if (!IDENTIFIER.matcher(id).matches() || id.startsWith(".."))
            throw new IllegalArgumentException("Invalid NASM identifier: " + id);
        // Dot-prefixed labels are module-local in AGM, independent of NASM's preceding label.
        if (id.startsWith(".")) {
            if (symbol.binding() != AsmBinding.LOCAL)
                throw new IllegalArgumentException("Dot-prefixed symbol must be local: " + id);
            return "..@local" + id;
        }
        // Escape NASM keywords, including register names, without changing the COFF name.
        return "$" + id;
    }

    @Override
    public Void visitProgramNode(final AsmProgramNode node, final Void context) {
        output.append("bits ").append(mode.defaultAddressSize().bits()).append('\n');
        if (node.origin().isPresent()) {
            if (format != AsmNasmFormat.BIN) throw new IllegalArgumentException("ORG requires BIN");
            output.append("org ").append(node.origin().getAsLong()).append('\n');
        }
        node.symbols().constants().forEach((name, value) ->
                output.append(name).append(" equ ").append(value).append('\n'));
        for (final var symbol : node.symbols().symbols().values()) {
            final var id = name(symbol);
            if (symbol.binding() == AsmBinding.EXTERN && format == AsmNasmFormat.BIN)
                throw new IllegalArgumentException("Flat binary cannot link external symbol " + id);
            if (symbol.binding() != AsmBinding.LOCAL && format != AsmNasmFormat.BIN)
                output.append(lower(symbol.binding())).append(' ').append(id).append('\n');
        }
        return super.visitProgramNode(node, context);
    }

    private String attributes() {
        final var flags = section.flags();
        if (format == AsmNasmFormat.BIN)
            return flags.contains(UNINITIALIZED) ? "nobits" : "progbits";
        if (flags.equals(AsmSection.TEXT.flags()))
            return "code";
        if (flags.equals(AsmSection.DATA.flags()))
            return "data";
        if (flags.equals(AsmSection.RODATA.flags()))
            return "rdata";
        if (flags.equals(AsmSection.BSS.flags()))
            return "bss";
        throw new IllegalArgumentException("Unsupported NASM COFF section attributes: " + section);
    }

    @Override
    public Void visitSectionNode(final AsmSectionNode node, final Void context) {
        section = node.section();
        if (!SECTION.matcher(section.name()).matches())
            throw new IllegalArgumentException("Invalid NASM section: " + section.name());
        output.append("\nsection ").append(section.name()).append(' ').append(attributes());
        if (section.alignment() != 0) output.append(" align=").append(section.alignment());
        output.append('\n');
        return super.visitSectionNode(node, context);
    }

    @Override
    public Void visitFunctionNode(final AsmFunctionNode node, final Void context) {
        output.append(name(node.symbol())).append(":\n");
        return super.visitFunctionNode(node, context);
    }

    @Override
    public Void visitLabelNode(final AsmLabelNode node, final Void context) {
        if (node.position() != null) {
            output.append(name(node.symbol())).append(" equ ")
                    .append(offset(node.position().sectionStart() ? "$$" : "$", node.position().addend())).append('\n');
            return null;
        }
        output.append(name(node.symbol())).append(":\n");
        return null;
    }

    @Override
    public Void visitAlignNode(final AsmAlignNode node, final Void context) {
        final var flags = section.flags();
        final boolean bss = flags.contains(UNINITIALIZED);
        output.append(bss ? "    alignb " : "    align ").append(node.alignment());
        if (node.fill() != null)
            output.append(", db ").append(node.fill());
        else if (!bss && !flags.contains(EXECUTE))
            output.append(", db 0");
        output.append('\n');
        return null;
    }

    private static char suffix(final AsmOperandSize size) {
        return switch (size) {
            case BYTE -> 'b';
            case WORD -> 'w';
            case DWORD -> 'd';
            case QWORD -> 'q';
            case TWORD -> 't';
            case OWORD -> 'o';
            case YWORD -> 'y';
            case ENV14, ENV28, STATE94, STATE108 -> throw new IllegalArgumentException("Invalid storage width");
        };
    }

    private String difference(final AsmDifference value) {
        return offset(name(value.left()) + "-" + name(value.right()), value.addend());
    }

    @Override
    public Void visitReserveNode(final AsmReserveNode node, final Void context) {
        output.append("    res").append(suffix(node.size())).append(' ').append(
                node.difference() == null ? Long.toString(node.count()) : difference(node.difference())).append('\n');
        return null;
    }

    @Override
    public Void visitTimesNode(final AsmTimesNode node, final Void context) {
        output.append("    times ");
        for (final var part : node.count())
            output.append(part instanceof AsmTimesNode.Reference ref ? name(ref.symbol())
                    : ((AsmTimesNode.Literal) part).text()).append(' ');
        final var bytes = new StringJoiner(", ");
        for (final var value : node.unit().bytes()) bytes.add("0x" + HEX.toHexDigits(value));
        output.append("db ").append(bytes).append('\n');
        return null;
    }

    @Override
    public Void visitDataNode(final AsmDataNode node, final Void context) {
        // NASM integer literals are limited to 64 bits. Preserve wider bit patterns verbatim.
        final var size = node.size().bits() > 64 ? AsmOperandSize.BYTE : node.size();
        final var bytes = node.bytes();
        for (int i = 0; i < bytes.length; i += size.bytes()) {
            if (i % 16 == 0)
                output.append("    d").append(suffix(size)).append(' ');
            else
                output.append(", ");
            final var reference = node.references().get(i / size.bytes());
            if (reference != null) {
                final var subtract = node.subtrahends().get(i / size.bytes());
                final var expression = name(reference.symbol()) + (subtract == null ? "" : "-" + name(subtract));
                output.append(offset(expression, reference.addend()));
            } else {
                output.append("0x");
                for (int j = size.bytes() - 1; j >= 0; j--)
                    output.append(HEX.toHexDigits(bytes[i + j]));
            }
            if ((i + size.bytes()) % 16 == 0 || i + size.bytes() == bytes.length)
                output.append('\n');
        }
        return null;
    }

    private static String offset(final String expression, final long displacement) {
        if (expression.isEmpty())
            return Long.toString(displacement);
        if (displacement == 0)
            return expression;
        return expression + (displacement > 0 ? "+" : "") + displacement;
    }

    private String memory(final AsmMemory m, final boolean lea, final String after) {
        final var terms = new StringJoiner("+");
        if (m.base() != null && m.base() != RIP)
            terms.add(lower(m.base()));
        if (m.index() != null)
            terms.add(lower(m.index()) + "*" + m.scale());
        if (m.symbol() != null)
            terms.add(name(m.symbol()) + (m.subtract() == null ? "" : "-" + name(m.subtract())));
        else if (m.base() == RIP)
            terms.add(after);
        final var prefix = m.disp8() ? "byte " : m.disp32() ? "dword " : m.base() == RIP ? "rel " :
                mode == AsmMode.BITS64 && m.base() == null && m.index() == null ? "abs " : "";
        // Two constant terms can change NASM's SIB base preference even when their sum is unchanged.
        final var hint = m.splitDisplacement() ? (m.displacement() == 0 ? "+0+0" : "+0") : "";
        return (lea ? "" : lower(m.size()) + " ") + "[" + prefix + offset(terms.toString(), m.displacement()) + hint + "]";
    }

    @Override
    public Void visitInstructionNode(final AsmInstructionNode node, final Void context) {
        output.append("    ");
        final var args = new StringJoiner(", ");
        String after = null;
        if (node.encoding().addressPrefix())
            output.append('a').append(node.implicitAddressSizeIn(mode).bits()).append(' ');
        final boolean implicit = node.encoding() == AsmInstructionNode.Encoding.IMPLICIT_TOP;
        for (final var operand : implicit ? node.operands().subList(1, 2) : node.operands()) {
            args.add(switch (operand) {
                case AsmRegister r -> lower(r);
                case AsmImmediate i -> (node.encoding() == AsmInstructionNode.Encoding.SIGNED_BYTE ? "byte " : "")
                        + i.value();
                case AsmDifference value -> difference(value);
                case AsmSymbolReference ref -> offset(name(ref.symbol()), ref.addend());
                case AsmMemory m -> {
                    final var width = m.addressSizeIn(mode);
                    if (width != mode.defaultAddressSize())
                        output.append('a').append(width.bits()).append(' ');
                    if (m.base() == RIP && m.symbol() == null)
                        after = "..@after" + nextLabel++;
                    yield memory(m, node.opcode() == AsmOpcode.LEA || switch (m.size()) {
                        case ENV14, ENV28, STATE94, STATE108 -> true;
                        default -> false;
                    }, after);
                }
                default -> throw new IllegalArgumentException("Unsupported operand: " + operand);
            });
        }
        output.append(node.opcode() == AsmOpcode.JMP_SECTION ? "jmp $$" : lower(node.opcode()).replace('_', ' '));
        if (node.encoding() == AsmInstructionNode.Encoding.SHORT) output.append(" short");
        if (node.encoding() == AsmInstructionNode.Encoding.NEAR) output.append(" near");
        if (args.length() > 0)
            output.append(' ').append(args);
        output.append('\n');
        if (after != null)
            output.append(after).append(":\n");
        return null;
    }
}

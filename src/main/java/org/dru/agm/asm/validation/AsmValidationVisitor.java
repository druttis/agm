package org.dru.agm.asm.validation;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.AsmInstructions;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.AsmDifference;
import org.dru.agm.asm.operand.AsmMemory;
import org.dru.agm.asm.operand.AsmSymbolReference;

import java.util.*;

import static org.dru.agm.asm.module.AsmSectionFlag.*;

/** Checks module invariants. All declarations are visible before visiting the first section. */
public final class AsmValidationVisitor extends AsmAbstractVisitor<Void, Void> {
    private final AsmProgramNode program;
    private final Map<String, AsmSection> definitions = new HashMap<>();
    private final Map<AsmSymbol, Set<AsmSymbol>> differences = new HashMap<>();
    private final Set<String> sections = new HashSet<>();
    private AsmSection section;

    private AsmValidationVisitor(final AsmProgramNode program) {
        this.program = program;
    }

    public static void validate(final AsmProgramNode program) {
        program.accept(new AsmValidationVisitor(program), null);
    }

    @Override
    public Void visitProgramNode(final AsmProgramNode node, final Void context) {
        super.visitProgramNode(node, context);
        differences.forEach((left, rights) -> {
            final var owner = definitions.get(left.name());
            for (final var right : rights)
                if (owner == null || !owner.equals(definitions.get(right.name())))
                    throw new IllegalArgumentException("Symbol difference requires labels in the same section: "
                            + left.name() + "-" + right.name());
        });
        for (final var symbol : program.symbols().symbols().values())
            if (symbol.binding() != AsmBinding.EXTERN && !definitions.containsKey(symbol.name()))
                throw new IllegalArgumentException("Missing definition: " + symbol.name());
        return null;
    }

    @Override
    public Void visitSectionNode(final AsmSectionNode node, final Void context) {
        section = node.section();
        if (!sections.add(section.name()))
            throw error("Duplicate section");
        return super.visitSectionNode(node, context);
    }

    private IllegalArgumentException error(final String message) {
        return new IllegalArgumentException(section.name() + ": " + message);
    }

    private void declared(final AsmSymbol symbol) {
        final var declaration = program.symbols().symbols().get(symbol.name());
        if (declaration == null)
            throw error("Undeclared symbol: " + symbol.name());
        if (!declaration.equals(symbol))
            throw error("Conflicting declaration: " + symbol.name());
    }

    private void define(final AsmSymbol symbol) {
        declared(symbol);
        if (definitions.putIfAbsent(symbol.name(), section) != null)
            throw error("Duplicate definition: " + symbol.name());
        if (symbol.kind() == AsmSymbolKind.FUNCTION)
            requireCode(symbol.name());
    }

    private void requireCode(final String item) {
        if (!section.flags().contains(EXECUTE) || !section.flags().contains(INITIALIZED))
            throw error("Expected initialized executable section for " + item);
    }

    @Override
    public Void visitFunctionNode(final AsmFunctionNode node, final Void context) {
        define(node.symbol());
        return super.visitFunctionNode(node, context);
    }

    @Override
    public Void visitLabelNode(final AsmLabelNode node, final Void context) {
        define(node.symbol());
        return null;
    }

    @Override
    public Void visitAlignNode(final AsmAlignNode node, final Void context) {
        if (node.fill() != null && section.flags().contains(UNINITIALIZED))
            throw error("Cannot initialize alignment in BSS");
        return null;
    }

    @Override
    public Void visitTimesNode(final AsmTimesNode node, final Void context) {
        for (final var part : node.count())
            if (part instanceof AsmTimesNode.Reference ref) declared(ref.symbol());
        return super.visitTimesNode(node, context);
    }

    private void difference(final AsmSymbol left, final AsmSymbol right) {
        declared(left);
        declared(right);
        differences.computeIfAbsent(left, key -> new HashSet<>()).add(right);
    }

    @Override
    public Void visitDataNode(final AsmDataNode node, final Void context) {
        node.references().values().forEach(ref -> declared(ref.symbol()));
        node.subtrahends().forEach((index, right) -> difference(node.references().get(index).symbol(), right));
        if (!section.flags().contains(INITIALIZED))
            throw error("Initialized data in uninitialized section");
        return null;
    }

    @Override
    public Void visitReserveNode(final AsmReserveNode node, final Void context) {
        if (!section.flags().contains(UNINITIALIZED))
            throw error("Reserve requires uninitialized storage");
        if (node.difference() != null) difference(node.difference().left(), node.difference().right());
        else if (node.count() > Long.MAX_VALUE / node.size().bytes())
            throw error("Reservation byte count overflows");
        return null;
    }

    @Override
    public Void visitInstructionNode(final AsmInstructionNode node, final Void context) {
        requireCode(node.opcode().name());
        try {
            AsmInstructions.resolve(node, program.target());
        } catch (final IllegalArgumentException e) {
            throw new IllegalArgumentException(section.name() + ": " + e.getMessage(), e);
        }
        for (final var operand : node.operands()) {
            if (operand instanceof AsmDifference diff) difference(diff.left(), diff.right());
            if (operand instanceof AsmSymbolReference ref)
                declared(ref.symbol());
            if (operand instanceof AsmMemory memory && memory.symbol() != null)
                declared(memory.symbol());
            if (operand instanceof AsmMemory memory && memory.subtract() != null)
                declared(memory.subtract());
        }
        return null;
    }
}

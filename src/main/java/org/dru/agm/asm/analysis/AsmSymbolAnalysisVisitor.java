package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;

import java.util.*;

/** One reference per operand occurrence, including repeated uses of shared AST nodes. */
public final class AsmSymbolAnalysisVisitor extends AsmAbstractVisitor<Void, AsmTarget> {
    public enum Use { BRANCH, CALL, ADDRESS, MEMORY }
    /** Instruction is -1 for data and reservation expressions. */
    public record Reference(int instruction, AsmSymbol symbol, long addend, Use use) {}
    public record Result(List<Reference> references, Set<AsmFeature> features, boolean indirectControl) {}

    private final List<Reference> references = new ArrayList<>();
    private final Set<AsmFeature> features = EnumSet.noneOf(AsmFeature.class);
    private boolean indirect;
    private int index;

    private AsmSymbolAnalysisVisitor() {}

    public static Result analyze(final AsmProgramNode program) {
        AsmValidationVisitor.validate(program);
        final var visitor = new AsmSymbolAnalysisVisitor();
        program.accept(visitor, program.target());
        return new Result(List.copyOf(visitor.references), Set.copyOf(visitor.features), visitor.indirect);
    }

    @Override
    public Void visitTimesNode(final AsmTimesNode node, final AsmTarget target) {
        for (final var part : node.count())
            if (part instanceof AsmTimesNode.Reference ref)
                references.add(new Reference(-1, ref.symbol(), 0, Use.ADDRESS));
        return super.visitTimesNode(node, target);
    }

    private void difference(final int site, final AsmDifference value) {
        references.add(new Reference(site, value.left(), value.addend(), Use.ADDRESS));
        references.add(new Reference(site, value.right(), 0, Use.ADDRESS));
    }

    @Override
    public Void visitReserveNode(final AsmReserveNode node, final AsmTarget target) {
        if (node.difference() != null) difference(-1, node.difference());
        return null;
    }

    @Override
    public Void visitDataNode(final AsmDataNode node, final AsmTarget target) {
        node.references().forEach((index, ref) -> {
            references.add(new Reference(-1, ref.symbol(), ref.addend(), Use.ADDRESS));
            final var subtract = node.subtrahends().get(index);
            if (subtract != null) references.add(new Reference(-1, subtract, 0, Use.ADDRESS));
        });
        return null;
    }

    @Override
    public Void visitInstructionNode(final AsmInstructionNode node, final AsmTarget target) {
        features.addAll(AsmInstructions.resolve(node, target).requiredFeatures());
        final var use = switch (AsmEffects.analyze(node, target).flow()) {
            case BRANCH, JUMP -> Use.BRANCH;
            case CALL -> Use.CALL;
            default -> Use.ADDRESS;
        };
        if (use != Use.ADDRESS && node.operands().isEmpty()) indirect = true;
        for (final var operand : node.operands()) {
            if (operand instanceof AsmDifference diff) difference(index, diff);
            else if (operand instanceof AsmSymbolReference ref)
                references.add(new Reference(index, ref.symbol(), ref.addend(), use));
            else {
                if (use != Use.ADDRESS)
                    indirect = true;
                if (operand instanceof AsmMemory m && m.subtract() != null)
                    references.add(new Reference(index, m.subtract(), 0, Use.ADDRESS));
                if (operand instanceof AsmMemory m && m.symbol() != null)
                    references.add(new Reference(index, m.symbol(), m.displacement(),
                            node.opcode() == AsmOpcode.LEA ? Use.ADDRESS : Use.MEMORY));
            }
        }
        index++;
        return null;
    }
}

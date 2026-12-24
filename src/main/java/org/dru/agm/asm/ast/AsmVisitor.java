package org.dru.agm.asm.ast;

public interface AsmVisitor<R, D> {
    R visitInstructionNode(AsmInstructionNode node, D context);
    R visitProgramNode(AsmProgramNode node, D context);
    R visitSectionNode(AsmSectionNode node, D context);
    R visitFunctionNode(AsmFunctionNode node, D context);
    R visitBlockNode(AsmBlockNode node, D context);
    R visitLabelNode(AsmLabelNode node, D context);
    R visitDataNode(AsmDataNode node, D context);
    R visitTimesNode(AsmTimesNode node, D context);
    R visitReserveNode(AsmReserveNode node, D context);
    R visitAlignNode(AsmAlignNode node, D context);
}

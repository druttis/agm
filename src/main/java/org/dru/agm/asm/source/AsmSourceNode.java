package org.dru.agm.asm.source;

/** Source syntax is independent of the executable AsmNode hierarchy. */
public sealed interface AsmSourceNode permits AsmRawLineNode, AsmDefineNode, AsmUndefNode,
        AsmAssignNode, AsmIncludeNode, AsmConditionalNode, AsmMacroNode, AsmMacroCallNode, AsmRepeatNode {
    AsmSourceLine line();

    default AsmSourceSpan span() { return line().span(); }

    <D> void accept(AsmSourceVisitor<D> visitor, D context);
}

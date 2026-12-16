package org.dru.agm.asm.ast;

import java.util.List;

public abstract class AsmNode {
    public abstract <R, D> R accept(final AsmVisitor<R, D> visitor, final D context);

    static List<AsmNode> copyChildren(final List<? extends AsmNode> children, final boolean allowFunctions) {
        final List<AsmNode> copy = List.copyOf(children);
        for (final var child : copy)
            if (child instanceof AsmProgramNode || child instanceof AsmSectionNode
                    || !allowFunctions && child instanceof AsmFunctionNode)
                throw new IllegalArgumentException("Invalid child: " + child.getClass().getSimpleName());
        return copy;
    }

    static boolean sameNodes(final List<? extends AsmNode> a, final List<? extends AsmNode> b) {
        if (a == b)
            return true;
        if (a.size() != b.size())
            return false;
        final var iterator = b.iterator();
        for (final var node : a)
            if (node != iterator.next())
                return false;
        return true;
    }
}

package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

public final class Programs {
    private Programs() {}

    public static AsmProgramNode program(final AsmNode... nodes) {
        final var labels = new ArrayList<AsmSymbol>();
        for (final var node : nodes)
            if (node instanceof AsmLabelNode l)
                labels.add(l.symbol());
        return new AsmProgramNode(new AsmTarget(AsmMode.BITS64, Set.of(AsmFeature.values())),
                new AsmSymbolTable(labels, List.of()), List.of(new AsmSectionNode(AsmSection.TEXT, List.of(nodes))));
    }
}

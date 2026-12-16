package org.dru.agm.asm.ast;

import org.dru.agm.asm.x86.AsmOperandSize;

import java.util.Objects;

/** Count is measured in elements, not bytes. */
public final class AsmReserveNode extends AsmNode {
    private final AsmOperandSize size;
    private final long count;

    public AsmReserveNode(final AsmOperandSize size, final long count) {
        this.size = Objects.requireNonNull(size, "size");
        this.count = count;
        if (count < 0)
            throw new IllegalArgumentException("Negative element count");
    }

    public AsmOperandSize size() {
        return size;
    }

    public long count() {
        return count;
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitReserveNode(this, context);
    }
}

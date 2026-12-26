package org.dru.agm.asm.ast;

import org.dru.agm.asm.operand.AsmDifference;
import org.dru.agm.asm.x86.AsmOperandSize;

import java.util.Objects;

/** Count is measured in elements, not bytes. */
public final class AsmReserveNode extends AsmNode {
    private final AsmOperandSize size;
    private final long count;
    private final AsmDifference difference;

    public AsmReserveNode(final AsmOperandSize size, final long count) {
        this.size = Objects.requireNonNull(size, "size");
        this.count = count;
        this.difference = null;
        if (count < 0)
            throw new IllegalArgumentException("Negative element count");
    }

    public AsmReserveNode(final AsmOperandSize size, final AsmDifference difference) {
        this.size = Objects.requireNonNull(size);
        this.count = 0;
        this.difference = Objects.requireNonNull(difference);
    }

    public AsmDifference difference() {
        return difference;
    }

    public AsmOperandSize size() {
        return size;
    }

    public long count() {
        if (difference != null) throw new IllegalStateException("Reservation depends on section layout");
        return count;
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitReserveNode(this, context);
    }
}

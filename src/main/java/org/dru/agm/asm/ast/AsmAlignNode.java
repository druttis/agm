package org.dru.agm.asm.ast;

/** Alignment in bytes. Padding depends on the containing section. */
public final class AsmAlignNode extends AsmNode {
    private final int alignment;

    private final Integer fill;

    public Integer fill() {
        return fill;
    }

    public AsmAlignNode(final int alignment) {
        this(alignment, null);
    }

    public AsmAlignNode(final int alignment, final Integer fill) {
        if (fill != null && (fill < 0 || fill > 255))
            throw new IllegalArgumentException("Expected byte fill");
        this.fill = fill;
        this.alignment = alignment;
        if (alignment <= 0 || Integer.bitCount(alignment) != 1)
            throw new IllegalArgumentException("Alignment must be a positive power of two");
    }

    public int alignment() {
        return alignment;
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitAlignNode(this, context);
    }
}

package org.dru.agm.asm.ast;

import org.dru.agm.asm.x86.AsmOperandSize;

import java.util.Objects;

/** Raw little-endian data grouped into elements of the declared size. */
public final class AsmDataNode extends AsmNode {
    private final AsmOperandSize size;
    private final byte[] bytes;

    public AsmDataNode(final AsmOperandSize size, final byte[] bytes) {
        this.size = Objects.requireNonNull(size, "size");
        this.bytes = bytes.clone();
        if (bytes.length == 0 || bytes.length % size.bytes() != 0)
            throw new IllegalArgumentException("Expected whole, nonempty data elements");
    }

    public AsmOperandSize size() {
        return size;
    }

    public byte[] bytes() {
        return bytes.clone();
    }

    @Override
    public <R, D> R accept(final AsmVisitor<R, D> visitor, final D context) {
        return visitor.visitDataNode(this, context);
    }
}

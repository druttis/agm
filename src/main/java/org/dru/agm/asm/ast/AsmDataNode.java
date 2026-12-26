package org.dru.agm.asm.ast;

import org.dru.agm.asm.module.AsmSymbol;
import org.dru.agm.asm.x86.AsmOperandSize;

import org.dru.agm.asm.operand.AsmSymbolReference;
import java.util.*;

/** Raw little-endian data grouped into elements of the declared size. */
public final class AsmDataNode extends AsmNode {
    private final Map<Integer, AsmSymbol> subtrahends;
    private final AsmOperandSize size;
    private final byte[] bytes;
    private final Map<Integer, AsmSymbolReference> references;

    public AsmDataNode(final AsmOperandSize size, final byte[] bytes) {
        this(size, bytes, Map.of());
    }

    public AsmDataNode(final AsmOperandSize size, final byte[] bytes,
                       final Map<Integer, AsmSymbolReference> references) {
        this(size, bytes, references, Map.of());
    }

    public AsmDataNode(final AsmOperandSize size, final byte[] bytes,
                       final Map<Integer, AsmSymbolReference> references,
                       final Map<Integer, AsmSymbol> subtrahends) {
        this.subtrahends = Map.copyOf(subtrahends);
        if (!references.keySet().containsAll(subtrahends.keySet()))
            throw new IllegalArgumentException("Missing positive symbol in data difference");
        this.references = Collections.unmodifiableMap(new TreeMap<>(references));
        this.size = Objects.requireNonNull(size, "size");
        this.bytes = bytes.clone();
        if (bytes.length == 0 || bytes.length % size.bytes() != 0)
            throw new IllegalArgumentException("Expected whole, nonempty data elements");
        this.references.forEach((index, reference) -> {
            Objects.requireNonNull(reference);
            if (size.bits() > 64 || index < 0 || index >= bytes.length / size.bytes())
                throw new IllegalArgumentException("Invalid symbolic data element");
            for (int i = 0; i < size.bytes(); i++)
                if (this.bytes[index * size.bytes() + i] != 0)
                    throw new IllegalArgumentException("Nonzero relocation placeholder");
        });
    }

    /** Element indices whose zero placeholders are replaced by symbolic values. */
    public Map<Integer, AsmSymbolReference> references() {
        return references;
    }

    /** Symbols subtracted from the corresponding references at final assembly. */
    public Map<Integer, AsmSymbol> subtrahends() {
        return subtrahends;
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

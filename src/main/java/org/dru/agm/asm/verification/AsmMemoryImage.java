package org.dru.agm.asm.verification;

import java.util.*;

/** Sparse byte image. Unspecified bytes use the supplied default mapping. */
public record AsmMemoryImage(Cell fallback, Map<Long, Cell> cells, Long seed) {
    public record Cell(byte value, boolean readable, boolean writable) {}
    public record Fault(long address, boolean write) {}

    public static final AsmMemoryImage ZERO = new AsmMemoryImage(new Cell((byte) 0, true, true), Map.of());
    public static final AsmMemoryImage UNMAPPED = new AsmMemoryImage(new Cell((byte) 0, false, false), Map.of());

    public AsmMemoryImage(final Cell fallback, final Map<Long, Cell> cells) {
        this(fallback, cells, null);
    }

    /** Lazy reproducible input bytes, including for addresses calculated during execution. */
    public static AsmMemoryImage random(final long seed) {
        return new AsmMemoryImage(ZERO.fallback, Map.of(), seed);
    }

    private static Cell initial(final Cell fallback, final Long seed, final long address) {
        if (seed == null)
            return fallback;
        return new Cell((byte) new SplittableRandom(seed ^ address).nextInt(), fallback.readable, fallback.writable);
    }

    public AsmMemoryImage {
        Objects.requireNonNull(fallback);
        final var copy = new HashMap<>(cells);
        copy.entrySet().removeIf(e -> initial(fallback, seed, e.getKey()).equals(e.getValue()));
        cells = Map.copyOf(copy);
    }

    public Cell at(final long address) {
        final var value = cells.get(address);
        return value != null ? value : initial(fallback, seed, address);
    }

    public AsmMemoryImage map(final long base, final byte[] bytes, final boolean read, final boolean write) {
        final var copy = new HashMap<>(cells);
        for (int i = 0; i < bytes.length; i++)
            copy.put(base + i, new Cell(bytes[i], read, write));
        return new AsmMemoryImage(fallback, copy, seed);
    }

    static final class Denied extends RuntimeException {
        final Fault fault;

        Denied(final long address, final boolean write) {
            fault = new Fault(address, write);
        }
    }

    long load(final long base, final int bytes) {
        long value = 0;
        for (int i = 0; i < bytes; i++) {
            final var cell = at(base + i);
            if (!cell.readable)
                throw new Denied(base + i, false);
            value |= (cell.value & 255L) << (8 * i);
        }
        return value;
    }

    AsmMemoryImage store(final long base, final int bytes, final long value) {
        final var copy = new HashMap<>(cells);
        for (int i = 0; i < bytes; i++) {
            final var cell = at(base + i);
            if (!cell.writable)
                throw new Denied(base + i, true);
            copy.put(base + i, new Cell((byte) (value >>> (8 * i)), cell.readable, true));
        }
        return new AsmMemoryImage(fallback, copy, seed);
    }
}

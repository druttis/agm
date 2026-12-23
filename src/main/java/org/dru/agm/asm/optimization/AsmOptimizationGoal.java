package org.dru.agm.asm.optimization;

public enum AsmOptimizationGoal {
    SIZE, SPEED, BALANCED, COMPRESSED_SIZE;

    public static final java.util.List<AsmOptimizationGoal> OBJECT_GOALS =
            java.util.List.of(SIZE, SPEED, BALANCED);

    public void requireObjectGoal() {
        if (this == COMPRESSED_SIZE)
            throw new IllegalArgumentException("COMPRESSED_SIZE requires AsmCompressedSize.search and explicit link tools");
    }

    public double score(final long bytes, final long cycles) {
        return switch (this) {
            case SIZE -> bytes;
            case COMPRESSED_SIZE -> throw new IllegalArgumentException("Missing linked size");
            case SPEED -> cycles;
            case BALANCED -> bytes + 2.0 * cycles;
        };
    }
}

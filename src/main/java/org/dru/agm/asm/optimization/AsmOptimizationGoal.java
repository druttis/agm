package org.dru.agm.asm.optimization;

public enum AsmOptimizationGoal {
    SIZE, SPEED, BALANCED;

    public double score(final long bytes, final long cycles) {
        return switch (this) {
            case SIZE -> bytes;
            case SPEED -> cycles;
            case BALANCED -> bytes + 2.0 * cycles;
        };
    }
}

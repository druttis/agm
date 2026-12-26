package org.dru.agm.asm.x86;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/** Features describe permitted code generation, independent of the host CPU. */
public record AsmTarget(AsmMode mode, Set<AsmFeature> features) {
    public AsmTarget {
        Objects.requireNonNull(mode, "mode");
        final var enabled = EnumSet.noneOf(AsmFeature.class);
        enabled.addAll(features);
        if (enabled.contains(AsmFeature.AVX2)) enabled.add(AsmFeature.AVX);
        if (enabled.contains(AsmFeature.THREEDNOW)) enabled.add(AsmFeature.MMX);
        if (enabled.contains(AsmFeature.SSE41) || enabled.contains(AsmFeature.AVX)) enabled.add(AsmFeature.SSE3);
        if (enabled.contains(AsmFeature.SSE3)) enabled.add(AsmFeature.SSE2);
        if (enabled.contains(AsmFeature.SSE2))
            enabled.add(AsmFeature.SSE);
        features = Set.copyOf(enabled);
    }

    public boolean supports(final AsmFeature feature) {
        return features.contains(feature);
    }
}

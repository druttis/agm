package org.dru.agm.asm.optimization;

/** Approximate bit cost, mixing an adaptive byte histogram with two-byte context predictions. */
public final class AsmCompressionModel {
    private static final double LOG_TWO = Math.log(2);

    private AsmCompressionModel() {}

    public static double bits(final byte[] bytes) {
        final int[] histogram = new int[256];
        final int[] predictions = new int[4096];
        double bits = 0;
        int context = 0;
        for (int i = 0; i < bytes.length; i++) {
            final int value = Byte.toUnsignedInt(bytes[i]);
            final int slot = (context ^ (context >>> 4)) & 4095;
            final int prediction = predictions[slot];
            double probability = (histogram[value] + 0.125) / (i + 32.0);
            if (i >= 2) {
                if (prediction != 0 && (prediction >>> 8) == context + 1)
                    probability = probability * 0.25 + ((prediction & 255) == value ? 0.75 : 0);
                predictions[slot] = ((context + 1) << 8) | value;
            }
            bits -= Math.log(probability);
            histogram[value]++;
            context = ((context << 8) | value) & 65535;
        }
        return bits / LOG_TWO;
    }
}

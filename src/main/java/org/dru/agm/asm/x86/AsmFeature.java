package org.dru.agm.asm.x86;

/** Instruction sets allowed by the caller. SSE2 includes SSE. */
public enum AsmFeature {
    X87, MMX, SSE, SSE2, SSE3, CMOV, SSE41, AVX, AVX2, BMI1, XSAVE, THREEDNOW
}

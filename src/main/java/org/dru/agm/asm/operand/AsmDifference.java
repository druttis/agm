package org.dru.agm.asm.operand;

import org.dru.agm.asm.module.AsmSymbol;

import java.util.Objects;

/** Absolute value left - right + addend, resolved by NASM after layout. */
public record AsmDifference(AsmSymbol left, AsmSymbol right, long addend) implements AsmOperand {
    public AsmDifference {
        Objects.requireNonNull(left);
        Objects.requireNonNull(right);
    }
}

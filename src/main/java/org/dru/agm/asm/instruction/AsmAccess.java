package org.dru.agm.asm.instruction;

/** Access to the value operand. ADDRESS only evaluates address registers. */
public enum AsmAccess {
    READ, WRITE, READ_WRITE, ADDRESS
}

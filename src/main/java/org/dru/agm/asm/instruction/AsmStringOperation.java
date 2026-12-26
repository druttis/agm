package org.dru.agm.asm.instruction;

import org.dru.agm.asm.x86.AsmRegister;

import java.util.EnumMap;

import static org.dru.agm.asm.x86.AsmRegister.*;

/** Implicit string operands. MOVSD with explicit operands is an SSE2 instruction. */
public record AsmStringOperation(Kind kind, int bytes, AsmRegister accumulator) {
    public enum Kind { MOVS, LODS, STOS, CMPS, SCAS, INS, OUTS }

    private static final EnumMap<AsmOpcode, AsmStringOperation> TABLE = new EnumMap<>(AsmOpcode.class);

    static {
        for (final var kind : Kind.values()) {
            for (final var reg : new AsmRegister[]{AL, AX, EAX, RAX}) {
                final int bytes = reg.size().bytes();
                if (bytes == 8 && (kind == Kind.INS || kind == Kind.OUTS)) continue;
                final var operation = new AsmStringOperation(kind, bytes, reg);
                final var name = kind.name() + "BWDQ".charAt(Integer.numberOfTrailingZeros(bytes));
                TABLE.put(AsmOpcode.valueOf(name), operation);
                TABLE.put(AsmOpcode.valueOf("REP_" + name), operation);
                if (operation.compares()) TABLE.put(AsmOpcode.valueOf("REPNE_" + name), operation);
            }
        }
    }

    public static AsmStringOperation of(final AsmOpcode opcode) {
        return TABLE.get(opcode);
    }

    public boolean compares() { return kind == Kind.CMPS || kind == Kind.SCAS; }
    public boolean sourceIndex() { return kind == Kind.MOVS || kind == Kind.LODS || kind == Kind.CMPS || kind == Kind.OUTS; }
    public boolean destinationIndex() { return kind != Kind.LODS && kind != Kind.OUTS; }
}

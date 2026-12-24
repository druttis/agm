package org.dru.agm.asm.analysis;

import org.dru.agm.asm.ast.AsmInstructionNode;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.instruction.AsmOpcode.*;

/** Bit i denotes byte i of an XMM, YMM or MMX register. Preserved bytes are not writes. */
public record AsmSimdAccess(Map<AsmRegister, Integer> reads, Map<AsmRegister, Integer> writes) {
    public AsmSimdAccess {
        reads = Map.copyOf(reads);
        writes = Map.copyOf(writes);
    }

    private static void mark(final Map<AsmRegister, Integer> map, final AsmOperand operand, final int mask) {
        if (operand instanceof AsmRegister r && (r.family() == AsmRegisterFamily.XMM
                || r.family() == AsmRegisterFamily.MMX))
            map.merge(r, mask & (-1 >>> (32 - r.size().bytes())), (a, b) -> a | b);
    }

    public static AsmSimdAccess analyze(final AsmInstructionNode node, final AsmTarget target) {
        final var form = AsmInstructions.resolve(node, target);
        final var reads = new EnumMap<AsmRegister, Integer>(AsmRegister.class);
        final var writes = new EnumMap<AsmRegister, Integer>(AsmRegister.class);
        final var args = node.operands();
        final var op = node.opcode();
        final int low = switch (op) {
            case MOVD, MOVSS, CVTSI2SS, ADDSS, SUBSS, MULSS, DIVSS, MINSS, MAXSS, SQRTSS, COMISS, UCOMISS -> 15;
            case MOVQ, MOVSD, ADDSD, SUBSD, MULSD, DIVSD, MINSD, MAXSD, SQRTSD, COMISD, UCOMISD -> 255;
            default -> -1;
        };
        if (op == VZEROUPPER) {
            for (int i = 0; i < (target.mode() == AsmMode.BITS64 ? 16 : 8); i++)
                writes.put(AsmRegister.valueOf("YMM" + i), 0xffff0000);
        } else if (op == MOVHLPS || op == MOVLHPS || op == MOVLPS || op == CVTPI2PS) {
            mark(reads, args.getLast(), op == MOVHLPS ? 0xff00 : 255);
            mark(writes, args.getFirst(), op == MOVLHPS ? 0xff00 : 255);
        } else if (op == SHUFPS || op == SHUFPD || op == PSHUFD) {
            final int control = (int) ((AsmImmediate) args.getLast()).value();
            final int count = op == SHUFPD ? 2 : 4;
            final int width = 16 / count;
            for (int i = 0; i < count; i++) {
                final int lane = (control >>> (i * (count / 2))) & (count - 1);
                final int source = op == PSHUFD || i >= count / 2 ? 1 : 0;
                mark(reads, args.get(source), ((1 << width) - 1) << (lane * width));
            }
            mark(writes, args.getFirst(), 65535);
        } else {
            for (int i = 0; i < args.size(); i++) {
                final var access = form.operands().get(i).access();
                final boolean move = op == MOVSS || op == MOVSD;
                final boolean preserved = i == 0 && (move || op == CVTSI2SS || op == SQRTSS || op == SQRTSD);
                if (!preserved && (access == AsmAccess.READ || access == AsmAccess.READ_WRITE))
                    mark(reads, args.get(i), low);
                if (access == AsmAccess.WRITE || access == AsmAccess.READ_WRITE) {
                    final boolean full = op == MOVD || op == MOVQ || move && args.getLast() instanceof AsmMemory;
                    mark(writes, args.get(i), full ? 65535 : low);
                }
            }
        }
        if ((form.feature() == AsmFeature.AVX || form.feature() == AsmFeature.AVX2)
                && !args.isEmpty() && args.getFirst() instanceof AsmRegister dst
                && dst.size() == AsmOperandSize.OWORD && writes.containsKey(dst))
            writes.put(AsmRegister.valueOf("YMM" + dst.index()), -1);
        return new AsmSimdAccess(reads, writes);
    }
}

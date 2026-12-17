package org.dru.agm.asm.verification;

import org.dru.agm.asm.optimization.AsmCallingConvention;
import org.dru.agm.asm.x86.*;

import java.util.*;

import static org.dru.agm.asm.x86.AsmRegister.*;

/** Integer functions with one native-word result and native-word arguments. */
public enum AsmAbi {
    WIN32_CDECL(AsmCallingConvention.WIN32_CDECL, ESP, EAX, List.of(), List.of(EBX, EBP, ESI, EDI)),
    WIN64(AsmCallingConvention.WIN64, RSP, RAX, List.of(RCX, RDX, R8, R9),
            List.of(RBX, RBP, RSI, RDI, R12, R13, R14, R15));

    private final AsmCallingConvention convention;
    private final AsmRegister stack;
    private final AsmRegister result;
    private final List<AsmRegister> arguments;
    private final List<AsmRegister> preserved;

    AsmAbi(final AsmCallingConvention convention, final AsmRegister stack, final AsmRegister result,
           final List<AsmRegister> arguments, final List<AsmRegister> preserved) {
        this.convention = convention;
        this.stack = stack;
        this.result = result;
        this.arguments = arguments;
        this.preserved = preserved;
    }

    public AsmCallingConvention convention() { return convention; }
    public AsmRegister stackPointer() { return stack; }
    public AsmRegister result() { return result; }
    public List<AsmRegister> argumentRegisters() { return arguments; }
    public List<AsmRegister> preserved() { return preserved; }
    public int alignment() { return this == WIN64 ? 16 : 4; }
    public int shadowBytes() { return this == WIN64 ? 32 : 0; }
    public int word() { return stack.size().bytes(); }

    long narrow(final long value) {
        return this == WIN64 ? value : value & 0xffff_ffffL;
    }

    long sp(final AsmEmulator.State state) {
        return narrow(state.registers().get(stack.index()));
    }

    boolean saved(final AsmEmulator.State before, final AsmEmulator.State after) {
        return preserved.stream().allMatch(r -> narrow(before.registers().get(r.index()))
                == narrow(after.registers().get(r.index())));
    }

    /** The caller owns the stack arguments. RET removes only the return address. */
    public AsmEmulator.State enter(final AsmEmulator.State caller, final long callerSp, final long... values) {
        if (caller.fault() != null || callerSp != narrow(callerSp) || callerSp % alignment() != 0
                || Long.compareUnsigned(callerSp, word()) < 0)
            throw new IllegalArgumentException("Invalid caller state or stack alignment");
        final var regs = new ArrayList<>(caller.registers());
        regs.replaceAll(this::narrow);
        regs.set(stack.index(), callerSp - word());
        var memory = caller.memory().store(callerSp - word(), word(), -1);
        for (int i = 0; i < values.length; i++) {
            if (i < arguments.size())
                regs.set(arguments.get(i).index(), values[i]);
            else
                memory = memory.store(narrow(callerSp + (long) i * word()), word(), values[i]);
        }
        return new AsmEmulator.State(regs, caller.flags(), memory, null);
    }
}

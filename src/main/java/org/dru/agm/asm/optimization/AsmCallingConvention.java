package org.dru.agm.asm.optimization;

import org.dru.agm.asm.x86.*;

import java.util.List;
import java.util.Objects;

import static org.dru.agm.asm.x86.AsmRegister.*;

/** Ordered scratch families. Saved families require preservation by an enclosing routine. */
public record AsmCallingConvention(AsmMode mode, List<AsmRegister> volatileRegisters,
                                   List<AsmRegister> savedRegisters) {
    public static final AsmCallingConvention WIN32_CDECL =
            new AsmCallingConvention(AsmMode.BITS32, List.of(ECX, EDX, EAX), List.of());
    public static final AsmCallingConvention WIN64 =
            new AsmCallingConvention(AsmMode.BITS64, List.of(R10, R11, RAX, RCX, RDX, R8, R9), List.of());

    public AsmCallingConvention {
        Objects.requireNonNull(mode, "mode");
        volatileRegisters = List.copyOf(volatileRegisters);
        savedRegisters = List.copyOf(savedRegisters);
        final var indices = new java.util.HashSet<Integer>();
        for (final var group : List.of(volatileRegisters, savedRegisters))
            for (final var reg : group)
                if (reg.family() != AsmRegisterFamily.GPR || reg.index() == SP.index()
                        || reg.size().bits() != mode.defaultAddressSize().bits() || !indices.add(reg.index()))
                    throw new IllegalArgumentException("Invalid scratch register " + reg);
    }
}

package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

import java.lang.foreign.*;
import java.nio.file.Path;
import java.util.*;

import static java.lang.foreign.ValueLayout.*;
import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmOperandSize.OWORD;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
@EnabledOnOs(value = OS.WINDOWS, architectures = {"amd64", "x86_64"})
class AsmSimdNativeTest {
    @TempDir Path temp;

    private static AsmProgramNode sample(final AsmOpcode op) {
        return program(new AsmInstructionNode(MOVDQU, XMM0, new AsmMemory(OWORD, RCX, 16)),
                new AsmInstructionNode(MOVDQU, XMM1, new AsmMemory(OWORD, RCX, 32)),
                new AsmInstructionNode(op, XMM0, XMM1),
                new AsmInstructionNode(MOVDQU, new AsmMemory(OWORD, RCX, 48), XMM0));
    }

    private static void operands(final MemorySegment data, final boolean single, final int trial) {
        final long[] values = single
                ? new long[]{0, 0x80000000L, 1, 0x807fffffL, 0x00800000, 0x00800001, 0x3f7ffffe, 0x3f000000, 0x3f7fffff, 0x3f800000,
                    0xbf800000L, 0x40400000, 0x7f7fffff, 0x7f800000, 0x7f800001, 0xffc00042L}
                : new long[]{0, Long.MIN_VALUE, 1, 0x800fffffffffffffL, 0x0010000000000000L, 0x0010000000000001L, 0x3feffffffffffffeL,
                    0x3fe0000000000000L, 0x3fefffffffffffffL, 0x3ff0000000000000L, 0xbff0000000000000L, 0x4008000000000000L,
                    0x7fefffffffffffffL, 0x7ff0000000000000L, 0x7ff0000000000001L, 0xfff8000000000042L};
        final int bytes = single ? 4 : 8;
        final var rng = new Random(trial);
        for (int i = 0; i < 32; i += bytes) {
            final int pair = i < 16 ? trial / values.length : trial % values.length;
            final long value = trial < values.length * values.length
                    ? values[(pair + (i % 16) / bytes) % values.length] : rng.nextLong();
            if (single)
                data.set(JAVA_INT, 16 + i, (int) value);
            else
                data.set(JAVA_LONG, 16 + i, value);
        }
    }

    @Test
    void compareMaskedResultsAndMxcsr() throws Throwable {
        final var ops = List.of(ADDSS, SUBSS, MULSS, DIVSS, MINSS, MAXSS, SQRTSS,
                ADDPS, SUBPS, MULPS, DIVPS, MINPS, MAXPS, SQRTPS,
                ADDSD, SUBSD, MULSD, DIVSD, MINSD, MAXSD, SQRTSD,
                ADDPD, SUBPD, MULPD, DIVPD, MINPD, MAXPD, SQRTPD);
        final var code = new StringBuilder("bits 64\nsection .text code\n");
        for (int i = 0; i < ops.size(); i++) {
            code.append("global sample").append(i).append("\nsample").append(i).append(":\n")
                    .append("    stmxcsr [rcx+8]\n    ldmxcsr [rcx]\n")
                    .append(AsmNasmWriterVisitor.generate(sample(ops.get(i)), AsmNasmFormat.WIN64))
                    .append("    stmxcsr [rcx+4]\n    ldmxcsr [rcx+8]\n    ret\n");
        }
        try (final var arena = Arena.ofConfined()) {
            final var library = new NativeReference(temp).assemble(arena, code, ops.size());
            final var data = arena.allocate(64, 16);
            for (int i = 0; i < ops.size(); i++) {
                final var p = sample(ops.get(i));
                final var handle = Linker.nativeLinker().downcallHandle(library.find("sample" + i).orElseThrow(),
                        FunctionDescriptor.ofVoid(ADDRESS));
                for (int mode = 0; mode < 16; mode++) {
                    final int csr = 0x1f80 | (mode & 7) << 13 | (mode & 8) << 3;
                    for (int trial = 0; trial < 16 * 16 + 7; trial++) {
                        operands(data, i < 14, trial);
                        data.set(JAVA_INT, 0, csr);
                        final var memory = AsmMemoryImage.ZERO.map(0, data.toArray(JAVA_BYTE), true, true);
                        final var cpu = new AsmEmulator.State(Collections.nCopies(16, 0L), Map.of(), memory, null);
                        final var input = new AsmSimdEmulator.State(cpu, Collections.nCopies(16, java.math.BigInteger.ZERO), csr);
                        final var model = AsmSimdEmulator.run(p, input);
                        assertEquals(AsmSimdEmulator.Outcome.COMPLETE, model.outcome());
                        handle.invokeExact(data);
                        final var context = ops.get(i) + " mode " + mode + " trial " + trial;
                        assertEquals(data.get(JAVA_INT, 4), model.state().mxcsr(), context);
                        for (int j = 48; j < 64; j++)
                            assertEquals(data.get(JAVA_BYTE, j), model.state().cpu().memory().at(j).value(), context);
                    }
                }
            }
        }
    }
}

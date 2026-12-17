package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.optimization.AsmOptimizer;
import org.dru.agm.asm.optimization.AsmX87Planner;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.*;
import org.junit.jupiter.api.io.TempDir;

import java.lang.foreign.*;
import java.nio.file.*;
import java.util.*;

import static java.lang.foreign.ValueLayout.*;
import static org.dru.agm.asm.analysis.Programs.program;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

@Tag("native")
@EnabledOnOs(value = OS.WINDOWS, architectures = {"amd64", "x86_64"})
class AsmX87NativeTest {
    @TempDir Path temp;

    private static AsmInstructionNode op(final AsmOpcode op, final AsmOperand... args) {
        return new AsmInstructionNode(op, args);
    }

    private static AsmProgramNode sample(final AsmOpcode operation, final AsmOperandSize size) {
        final var swap = op(FXCH, ST1);
        return program(op(FLD, new AsmMemory(TWORD, RCX, 8)), op(FLD1), swap, swap,
                op(FLD, ST0), op(FSTP, ST0), op(operation, ST1, ST0),
                op(FLD, ST0), op(FSTP, new AsmMemory(TWORD, RCX, 32)),
                op(FST, new AsmMemory(size, RCX, 24)), op(FSTP, ST0));
    }

    private static AsmProgramNode planned(final AsmOpcode op, final AsmOperandSize size) {
        final var x = AsmVirtualRegister.x87(0);
        final var one = AsmVirtualRegister.x87(1);
        final var result = AsmVirtualRegister.x87(2);
        final var calculation = switch (op) {
            case FADDP -> op(FADD, result, x, one);
            case FSUBRP -> op(FSUB, result, one, x);
            case FMULP -> op(FMUL, result, x, one);
            case FDIVRP -> op(FDIV, result, one, x);
            default -> throw new AssertionError(op);
        };
        return AsmX87Planner.lower(program(op(FLD, x, new AsmMemory(TWORD, RCX, 8)), op(FLD1, one),
                calculation, op(FST, new AsmMemory(size, RCX, 24), result),
                op(FSTP, new AsmMemory(TWORD, RCX, 32), result)));
    }

    private static String routine(final String name, final AsmProgramNode p) {
        final var source = AsmNasmWriterVisitor.generate(p, AsmNasmFormat.WIN64);
        return "global " + name + "\n" + name + ":\n" + """
                    sub rsp, 120
                    fnsave [rsp]
                    fldcw [rcx]
                """ + source + """
                    fnstsw [rcx+2]
                    frstor [rsp]
                    add rsp, 120
                    ret
                """;
    }

    @Test
    void compareProcessorBeforeAndAfterOptimization() throws Throwable {
        final var code = new StringBuilder("bits 64\nsection .text code\n");
        final var programs = new ArrayList<AsmProgramNode>();
        for (final var op : List.of(FADDP, FSUBRP, FMULP, FDIVRP)) {
            for (final var size : List.of(DWORD, QWORD)) {
                final var raw = sample(op, size);
                final var optimized = AsmOptimizer.optimizeX87(raw, 0);
                assertNotSame(raw, optimized);
                for (final var p : List.of(raw, optimized, planned(op, size))) {
                    final var name = "sample" + programs.size();
                    code.append(routine(name, p));
                    programs.add(p);
                }
            }
        }
        try (final var arena = Arena.ofConfined()) {
            final var library = new NativeReference(temp).assemble(arena, code, programs.size());
            final var data = arena.allocate(48, 16);
            final var reference = new ArrayList<byte[]>();
            for (int i = 0; i < programs.size(); i++) {
                if (i % 3 == 0)
                    reference.clear();
                int trial = 0;
                final var handle = Linker.nativeLinker().downcallHandle(library.find("sample" + i).orElseThrow(),
                        FunctionDescriptor.ofVoid(ADDRESS));
                for (final int pc : List.of(0, 2, 3)) {
                    for (int rc = 0; rc < 4; rc++) {
                        final int control = 0x7f | pc << 8 | rc << 10;
                        for (final var value : List.of(AsmFloat80.fromLong(3), AsmFloat80.ZERO.negate(),
                                new AsmFloat80(16383, Long.MIN_VALUE + 1), AsmFloat80.fromDouble(-0.1),
                                new AsmFloat80(0, 1), new AsmFloat80(32766, -1L),
                                AsmFloat80.fromDouble(Double.POSITIVE_INFINITY),
                                new AsmFloat80(32767, 0x8000000000000001L),
                                AsmFloat80.fromDouble(Double.NaN))) {
                            data.fill((byte) 0);
                            data.set(JAVA_SHORT, 0, (short) control);
                            data.set(JAVA_LONG, 8, value.significand());
                            data.set(JAVA_SHORT, 16, (short) value.signExponent());
                            final var image = AsmMemoryImage.ZERO.map(0, data.toArray(JAVA_BYTE), true, true);
                            final var input = new AsmEmulator.State(Collections.nCopies(16, 0L), Map.of(), image, null);
                            final var model = AsmX87Emulator.run(programs.get(i), AsmX87Emulator.State.empty(control), input);
                            assertEquals(AsmX87Emulator.Outcome.COMPLETE, model.outcome());
                            handle.invokeExact(data);
                            final var context = "sample " + i + " control " + control + " value " + value;
                            final var output = data.asSlice(24, 18).toArray(JAVA_BYTE);
                            if (i % 3 == 0)
                                reference.add(output);
                            else
                                assertArrayEquals(reference.get(trial), output, context);
                            trial++;
                            for (int j = 24; j < 42; j++)
                                assertEquals(model.memory().at(j).value(), data.get(JAVA_BYTE, j), context + " byte " + j);
                            // TOP and sticky exception flags are observable. The last pop can change C1.
                            assertEquals(model.fpu().status() & 0x38ff, data.get(JAVA_SHORT, 2) & 0x38ff, context);
                        }
                    }
                }
            }
        }
    }
}

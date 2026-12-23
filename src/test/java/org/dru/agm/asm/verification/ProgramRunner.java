package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.instruction.AsmEffects.Flag;
import org.dru.agm.asm.x86.*;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.dru.agm.asm.x86.AsmRegister.*;

/** Runs trusted, generated test fixtures only. Each native fragment has its own process. */
record ProgramRunner(Path directory, Duration timeout) {
    enum Backend { EMULATOR, WIN64 }
    enum Failure { ENVIRONMENT, PROGRAM, TIMEOUT, INCONCLUSIVE }

    static final class RunFailure extends IOException {
        final Failure failure;

        RunFailure(final Failure failure, final String message) {
            super(failure + ": " + message);
            this.failure = failure;
        }
    }

    record Result(Backend backend, AsmRegression.Replay replay, AsmRegression.Replay model) {}

    private static final List<AsmRegister> GPRS = List.of(RAX, RCX, RDX, RBX, RSP, RBP, RSI, RDI,
            R8, R9, R10, R11, R12, R13, R14, R15);
    private static final Map<Flag, Integer> BITS = Map.of(Flag.CF, 0, Flag.PF, 2, Flag.AF, 4,
            Flag.ZF, 6, Flag.SF, 7, Flag.DF, 10, Flag.OF, 11);

    static boolean windows64() {
        return System.getProperty("os.name").startsWith("Windows")
                && Set.of("amd64", "x86_64").contains(System.getProperty("os.arch"));
    }

    private static boolean direct(final AsmProgramNode p) {
        if (p.target().mode() != AsmMode.BITS64 || !p.symbols().symbols().isEmpty()
                || !p.symbols().constants().isEmpty()) return false;
        for (final var node : p.sections().getFirst().children()) {
            if (!(node instanceof AsmInstructionNode n)) return false;
            final var e = AsmEffects.analyze(n, p.target());
            if (e.flow() != AsmEffects.Flow.NEXT || e.readsMemory() || e.writesMemory() || e.mayTrap()
                    || e.reads().stream().anyMatch(RSP::overlaps) || e.writes().stream().anyMatch(RSP::overlaps))
                return false;
        }
        return true;
    }

    Result check(final AsmRegression test, final Path failures) throws IOException, InterruptedException {
        final var result = run(test);
        final var replay = result.replay();
        verify(test, failures, result.backend().name(), replay);
        if (result.backend() == Backend.WIN64) {
            final var model = result.model();
            verify(test, failures, "original vs emulator",
                    new AsmRegression.Replay(replay.original(), model.original(), test.observations()));
            verify(test, failures, "candidate vs emulator",
                    new AsmRegression.Replay(replay.candidate(), model.candidate(), test.observations()));
        }
        return result;
    }

    private static void verify(final AsmRegression test, final Path failures, final String stage,
                               final AsmRegression.Replay replay) throws IOException {
        final var difference = replay.difference();
        if (difference.isEmpty()) return;
        Files.createDirectories(failures);
        final var file = failures.resolve("case-" + UUID.randomUUID() + ".properties");
        test.save(file);
        throw new AssertionError(stage + " " + test.pass() + " seed=" + test.seed()
                + " " + difference.get() + " saved " + file);
    }

    Result run(final AsmRegression test) throws IOException, InterruptedException {
        final var reference = test.replay();
        if (!reference.complete()) {
            final var step = reference.original().inconclusive() ? reference.original() : reference.candidate();
            throw new RunFailure(step.steps() == test.limits().steps() ? Failure.TIMEOUT : Failure.INCONCLUSIVE,
                    "emulator at step " + step.steps());
        }
        if (!windows64() || !direct(test.original()) || !direct(test.candidate())
                || test.observations().stream().flatMap(o -> o.registers().stream()).anyMatch(RSP::overlaps)
                || !test.input().flags().keySet().containsAll(BITS.keySet())) {
            assemble(test.original(), "original", AsmNasmFormat.BIN, "");
            assemble(test.candidate(), "candidate", AsmNasmFormat.BIN, "");
            return new Result(Backend.EMULATOR, reference, reference);
        }
        final var left = execute(test.original(), "original", test.input(), reference.original());
        final var right = execute(test.candidate(), "candidate", test.input(), reference.candidate());
        return new Result(Backend.WIN64, new AsmRegression.Replay(left, right, test.observations()), reference);
    }

    private void assemble(final AsmProgramNode p, final String name, final AsmNasmFormat format,
                          final String wrapper) throws IOException, InterruptedException {
        final var source = AsmNasmWriterVisitor.generate(p, format);
        Files.writeString(directory.resolve(name + ".asm"), wrapper.isEmpty() ? source : wrapper.replace("@CODE@", source));
        command(false, System.getenv().getOrDefault("NASM_EXE", "nasm"), "-Werror", "-f", format.format(),
                "-o", name + (format == AsmNasmFormat.BIN ? ".bin" : ".obj"), name + ".asm");
    }

    private static String kernel() throws IOException {
        final var override = System.getenv("AGM_KERNEL32_LIB");
        if (override != null) return override;
        final var root = Path.of(System.getenv().getOrDefault("ProgramFiles(x86)", "C:/Program Files (x86)"),
                "Windows Kits", "10", "Lib");
        if (!Files.isDirectory(root)) return "kernel32.lib";
        try (final var versions = Files.list(root)) {
            return versions.map(v -> v.resolve("um/x64/kernel32.lib")).filter(Files::isRegularFile)
                    .map(Path::toString).max(String::compareTo).orElse("kernel32.lib");
        }
    }

    private static String wrapper(final AsmEmulator.State input) {
        final var code = new StringBuilder("""
                bits 64
                default rel
                extern GetStdHandle, WriteFile, ExitProcess
                global start
                section .bss
                result: resq 17
                written: resd 1
                section .text code
                start:
                    sub rsp, 40
                """);
        int flags = 2;
        for (final var bit : BITS.entrySet())
            if (input.flags().get(bit.getKey())) flags |= 1 << bit.getValue();
        code.append("push ").append(flags).append("\npopfq\n");
        for (final var r : GPRS)
            if (r != RSP) code.append("mov ").append(r).append(", ").append(input.registers().get(r.index())).append('\n');
        code.append("@CODE@\n");
        for (final var r : GPRS)
            if (r != RSP) code.append("mov [result+").append(8 * r.index()).append("], ").append(r).append('\n');
        return code.append("""
                    pushfq
                    pop qword [result+128]
                    cld
                    mov ecx, -11
                    call GetStdHandle
                    mov rcx, rax
                    lea rdx, [result]
                    mov r8d, 136
                    lea r9, [written]
                    mov qword [rsp+32], 0
                    call WriteFile
                    xor ecx, ecx
                    call ExitProcess
                """).toString();
    }

    private AsmEmulator.Execution execute(final AsmProgramNode program, final String name,
                                           final AsmEmulator.State input, final AsmEmulator.Execution reference)
            throws IOException, InterruptedException {
        assemble(program, name, AsmNasmFormat.WIN64, wrapper(input));
        command(false, NativeReference.linker(), "/nologo", "/nodefaultlib", "/entry:start", "/subsystem:console",
                "/out:" + name + ".exe", name + ".obj", kernel());
        final var bytes = command(true, directory.resolve(name + ".exe").toAbsolutePath().toString());
        if (bytes.length != 136) throw new RunFailure(Failure.ENVIRONMENT, name + " invalid result size " + bytes.length);
        final var buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        final var regs = new ArrayList<>(input.registers());
        for (final var r : GPRS)
            if (r != RSP) regs.set(r.index(), buffer.getLong(8 * r.index()));
        final long bits = buffer.getLong(128);
        final var flags = new EnumMap<Flag, Boolean>(Flag.class);
        // Architecturally undefined bits have no portable hardware value.
        for (final var f : reference.state().flags().keySet())
            flags.put(f, (bits & (1L << BITS.get(f))) != 0);
        return new AsmEmulator.Execution(new AsmEmulator.State(regs, flags, input.memory(), null),
                "#end", reference.steps());
    }

    byte[] command(final boolean program, final String... args) throws IOException, InterruptedException {
        final var log = directory.resolve("process.out");
        final var builder = new ProcessBuilder(args).directory(directory.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().remove("NASMENV");
        builder.environment().remove("LINK");
        builder.environment().remove("_LINK_");
        final Process process;
        try {
            process = builder.start();
        } catch (final IOException e) {
            throw new RunFailure(Failure.ENVIRONMENT, e.getMessage());
        }
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS))
                throw new RunFailure(Failure.TIMEOUT, args[0]);
            final var output = Files.readAllBytes(log);
            if (process.exitValue() != 0)
                throw new RunFailure(program ? Failure.PROGRAM : Failure.ENVIRONMENT,
                        args[0] + " exit " + process.exitValue() + " " + new String(output));
            return output;
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
        }
    }
}

package org.dru.agm.asm.optimization;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.module.AsmSymbol;
import org.dru.agm.asm.verification.AsmAbi;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Opt-in build and execution of trusted programs. Each run has its own output directory. */
public record AsmLinkedSize(AsmProgramNode program, String selected, Optional<Path> executable,
                            AsmGlobalSize objectSearch, List<Measurement> measurements) {
    public enum Status { MATCH, MISMATCH, TOOL_ERROR, TIMEOUT }

    /** Commands consume code.obj and produce plain.exe and packed.exe respectively. */
    public record Tools(List<String> plain, List<String> packed, int repetitions, int timeoutSeconds) {
        public Tools {
            plain = List.copyOf(plain);
            packed = List.copyOf(packed);
            if (plain.isEmpty() || packed.isEmpty() || repetitions < 1 || timeoutSeconds < 1)
                throw new IllegalArgumentException("Expected commands and positive limits");
        }

        public static Tools crinkler(final Path link, final Path crinkler, final Path startup,
                                     final Path sdkX86, final int repetitions) {
            final var inputs = List.of(startup.toAbsolutePath().toString(), "code.obj",
                    sdkX86.resolve("kernel32.lib").toAbsolutePath().toString(),
                    sdkX86.resolve("user32.lib").toAbsolutePath().toString());
            final var plain = new ArrayList<>(List.of(link.toAbsolutePath().toString(), "/nologo",
                    "/safeseh:no", "/subsystem:console", "/entry:start", "/nodefaultlib", "/out:plain.exe"));
            final var packed = packedCommand(crinkler, "start");
            plain.addAll(inputs);
            packed.addAll(inputs);
            return new Tools(plain, packed, repetitions, 15);
        }
    }

    private static ArrayList<String> packedCommand(final Path linker, final String entry) {
        return new ArrayList<>(List.of(linker.toAbsolutePath().toString(), "/SUBSYSTEM:CONSOLE",
                "/ENTRY:" + entry, "/COMPMODE:INSTANT", "/HASHTRIES:1", "/HASHSIZE:4", "/OUT:packed.exe"));
    }

    /** Assemble and pack a standalone Win32 source. Never execute the generated image. */
    public static byte[] packWin32(final String source, final Path linker, final Path startup,
                                   final String entry, final List<Path> libraries) throws IOException {
        final var command = packedCommand(linker, entry);
        command.add(startup.toAbsolutePath().toString());
        command.add("code.obj");
        for (final var library : libraries) command.add(library.toAbsolutePath().toString());
        final var dir = Files.createTempDirectory("agm-crinkler-");
        try {
            Files.writeString(dir.resolve("code.asm"), source);
            execute(dir, "nasm", List.of(System.getenv().getOrDefault("NASM_EXE", "nasm"), "-Werror",
                    "-f", "win32", "code.asm", "-o", "code.obj"), 30, true);
            execute(dir, "compress", command, 60, true);
            final var image = Files.readAllBytes(dir.resolve("packed.exe"));
            if (image.length < 2 || image[0] != 'M' || image[1] != 'Z')
                throw new IOException("Crinkler did not produce an executable");
            return image;
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Crinkler search interrupted", interrupted);
        } catch (final IOException | java.util.concurrent.TimeoutException failure) {
            final var log = dir.resolve(Files.exists(dir.resolve("compress.log")) ? "compress.log" : "nasm.log");
            final var message = Files.exists(log) ? new String(Files.readAllBytes(log)).strip() : "";
            throw new IOException(failure.getMessage() + "\n" + message, failure);
        } finally {
            try (final var files = Files.walk(dir)) {
                for (final var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }

    public record Run(Path directory, long plainBytes, long packedBytes, long plainNanos, long packedNanos,
                      Status status, String detail) {}

    public record Measurement(String path, long objectBytes, List<Run> runs) {
        public Measurement {
            runs = List.copyOf(runs);
        }

        public boolean accepted() {
            return !runs.isEmpty() && runs.stream().allMatch(r -> r.status() == Status.MATCH);
        }

        public LongSummaryStatistics sizes() {
            return runs.stream().filter(r -> r.packedBytes() > 0).mapToLong(Run::packedBytes).summaryStatistics();
        }
    }

    public AsmLinkedSize {
        measurements = List.copyOf(measurements);
    }

    /** Executes both outputs, observing the exit code specified by the caller for this fixture. */
    public static AsmLinkedSize search(final AsmProgramNode original, final AsmNasmFormat format,
                                       final int budget, final Set<AsmSymbol> additional,
                                       final Optional<AsmAbi> privateFrames, final Tools tools,
                                       final Path output, final int expectedExit) throws IOException, InterruptedException {
        if (format == AsmNasmFormat.BIN) throw new IllegalArgumentException("Expected an object format");
        final var candidates = new LinkedHashMap<String, AsmProgramNode>();
        candidates.put("original", original);
        final var search = AsmGlobalSize.search(original, format, budget, additional, privateFrames, candidates::put);
        final var payloads = new HashMap<String, Long>();
        payloads.put("original", search.original().bytes());
        for (final var trial : search.trials())
            trial.size().ifPresent(size -> payloads.put(trial.path(), size.bytes()));

        final var measurements = new ArrayList<Measurement>();
        Files.createDirectories(output);
        Measurement best = null;
        for (final var entry : candidates.entrySet()) {
            final var measurement = measure(entry.getKey(), entry.getValue(), payloads.get(entry.getKey()),
                    format, tools, output, expectedExit);
            measurements.add(measurement);
            if (!measurement.accepted()) {
                if (best == null) break;
                continue;
            }
            // Require a saving even across the observed variation between repeated builds.
            if (best == null || measurement.sizes().getMax() < best.sizes().getMin()) best = measurement;
        }
        if (best == null) return new AsmLinkedSize(original, "original", Optional.empty(), search, measurements);
        final var smallest = best.runs().stream().min(Comparator.comparingLong(Run::packedBytes)).orElseThrow();
        return new AsmLinkedSize(candidates.get(best.path()), best.path(),
                Optional.of(smallest.directory().resolve("packed.exe")), search, measurements);
    }

    static Measurement measure(final String path, final AsmProgramNode program, final long bytes,
                               final AsmNasmFormat format, final Tools tools, final Path output,
                               final int expectedExit) throws IOException, InterruptedException {
        final var source = AsmNasmWriterVisitor.generate(program, format);
        final var runs = new ArrayList<Run>();
        for (int i = 0; i < tools.repetitions(); i++)
            runs.add(measureOnce(source, format, tools, output, expectedExit));
        return new Measurement(path, bytes, runs);
    }

    static Run measureOnce(final String source, final AsmNasmFormat format, final Tools tools,
                           final Path output, final int expectedExit) throws IOException, InterruptedException {
        final var dir = Files.createTempDirectory(output.toAbsolutePath(), "agm-link-");
        Files.writeString(dir.resolve("code.asm"), source);
        return build(dir, format, tools, expectedExit);
    }

    private static Run build(final Path dir, final AsmNasmFormat format, final Tools tools,
                             final int expected) throws InterruptedException {
        long plain = 0, packed = 0, plainTime = 0, packedTime = 0;
        try {
            final int timeout = tools.timeoutSeconds();
            execute(dir, "nasm", List.of(System.getenv().getOrDefault("NASM_EXE", "nasm"), "-Werror",
                    "-f", format.format(), "code.asm", "-o", "code.obj"), timeout, true);
            final long start = System.nanoTime();
            execute(dir, "link", tools.plain(), timeout, true);
            plainTime = System.nanoTime() - start;
            final var a = dir.resolve("plain.exe");
            plain = Files.size(a);
            final int before = execute(dir, "before", List.of(a.toString()), timeout, false);
            final long compression = System.nanoTime();
            execute(dir, "compress", tools.packed(), timeout, true);
            packedTime = System.nanoTime() - compression;
            final var b = dir.resolve("packed.exe");
            packed = Files.size(b);
            final int after = execute(dir, "after", List.of(b.toString()), timeout, false);
            return new Run(dir, plain, packed, plainTime, packedTime,
                    before == expected && after == expected ? Status.MATCH : Status.MISMATCH,
                    "exit expected=" + expected + " plain=" + before + " packed=" + after);
        } catch (final java.util.concurrent.TimeoutException e) {
            return new Run(dir, plain, packed, plainTime, packedTime, Status.TIMEOUT, e.getMessage());
        } catch (final IOException e) {
            return new Run(dir, plain, packed, plainTime, packedTime, Status.TOOL_ERROR, e.getMessage());
        }
    }

    private static int execute(final Path dir, final String stage, final List<String> command,
                               final int seconds, final boolean tool)
            throws IOException, InterruptedException, java.util.concurrent.TimeoutException {
        final var builder = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(dir.resolve(stage + ".log").toFile());
        for (final String name : List.of("NASMENV", "LINK", "_LINK_")) builder.environment().remove(name);
        final var process = builder.start();
        try {
            process.getOutputStream().close();
            if (!process.waitFor(seconds, TimeUnit.SECONDS))
                throw new java.util.concurrent.TimeoutException(stage + " exceeded " + seconds + "s");
            if (tool && process.exitValue() != 0)
                throw new IOException(stage + " failed with " + process.exitValue() + ", see " + stage + ".log");
            return process.exitValue();
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}

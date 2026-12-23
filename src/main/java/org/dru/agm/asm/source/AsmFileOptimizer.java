package org.dru.agm.asm.source;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.optimization.AsmOptimizationSearch.Cost;
import org.dru.agm.asm.source.AsmPreprocessorVisitor.Options;
import org.dru.agm.asm.source.AsmSourceOptimizer.*;
import org.dru.agm.asm.verification.*;
import org.dru.agm.asm.x86.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static java.nio.file.StandardCopyOption.*;

/** One immutable configuration for preview and save. Each run reads a fresh snapshot. */
public record AsmFileOptimizer(AsmTarget target, AsmNasmFormat format, Options options,
                               Output output, AsmOptimizationGoal goal, AsmProcessor cpu,
                               AsmLocalSize.Contract localSize, boolean strict) {
    public AsmFileOptimizer(final AsmTarget target, final AsmNasmFormat format, final Options options,
                            final Output output, final AsmOptimizationGoal goal, final AsmProcessor cpu,
                            final AsmLocalSize.Contract localSize) {
        this(target, format, options, output, goal, cpu, localSize, false);
    }

    public AsmFileOptimizer(final AsmTarget target, final AsmNasmFormat format, final Options options,
                            final Output output, final AsmOptimizationGoal goal, final AsmProcessor cpu) {
        this(target, format, options, output, goal, cpu, null);
    }

    public AsmFileOptimizer {
        if (localSize != null && (goal != AsmOptimizationGoal.SIZE || format != AsmNasmFormat.WIN32
                || target.mode() != AsmMode.BITS32))
            throw new IllegalArgumentException("Local size proofs require --goal size and 32-bit Win32");
        Objects.requireNonNull(target);
        Objects.requireNonNull(options);
        Objects.requireNonNull(output);
        Objects.requireNonNull(goal);
        Objects.requireNonNull(cpu);
        if (!format.supports(target.mode())) throw new IllegalArgumentException("Incompatible NASM format");
    }

    public record Report(Path destination, boolean saved, Cost before, Cost after, String diff,
                         AsmVerification verification, List<Skip> skipped, List<String> details) {
        public Report(final Path destination, final boolean saved, final Cost before, final Cost after,
                      final String diff, final AsmVerification verification, final List<Skip> skipped) {
            this(destination, saved, before, after, diff, verification, skipped, List.of());
        }

        public Report {
            skipped = List.copyOf(skipped);
            details = List.copyOf(details);
        }

        public String summary() {
            final var lines = new StringJoiner("\n");
            lines.add((saved ? "Saved " : "Preview ") + destination);
            lines.add("NASM payload bytes " + before.bytes() + " -> " + after.bytes()
                    + ", estimated cycles " + before.cycles() + " -> " + after.cycles());
            lines.add("Verification " + verification.summary());
            details.forEach(lines::add);
            for (final var skip : skipped)
                lines.add("Skipped " + skip.span().file() + ":" + skip.span().line() + ":" + skip.span().column()
                        + " " + skip.reason() + (skip.trace().isEmpty() ? "" : " " + skip.trace()));
            if (!diff.isEmpty()) lines.add(diff);
            return lines.toString();
        }
    }

    public Report preview(final Path input, final Path destination) throws IOException {
        return run(input, destination, false, false);
    }

    public Report previewReplacement(final Path input) throws IOException {
        return run(input, null, true, false);
    }

    /** Null selects a sibling ending in .optimized.asm. */
    public Report save(final Path input, final Path destination) throws IOException {
        return run(input, destination, false, true);
    }

    public Report replaceOriginal(final Path input) throws IOException {
        return run(input, null, true, true);
    }

    private static Path sibling(final Path input) {
        final var name = input.getFileName().toString();
        final var base = name.toLowerCase(Locale.ROOT).endsWith(".asm") ? name.substring(0, name.length() - 4) : name;
        return input.resolveSibling(base + ".optimized.asm");
    }

    private Report run(final Path path, final Path destination, final boolean replace, final boolean save)
            throws IOException {
        final var input = path.toAbsolutePath().normalize();
        final var out = replace ? input : destination == null ? sibling(input) : destination.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(out) || Files.isDirectory(out))
            throw new IOException("Expected a regular destination file: " + out);
        if (!replace && (out.equals(input) || Files.exists(out) && Files.isSameFile(input, out)))
            throw new IOException("Use --in-place to replace the original");
        if (!Files.isDirectory(out.getParent())) throw new IOException("Missing output directory: " + out.getParent());

        final var source = AsmSourceFile.read(input, options.fallback());
        final var original = AsmPreprocessorVisitor.process(source, options);
        protect(original, input, out);
        final var parsed = AsmNasmParser.parse(original.expansion(), target);
        final var before = parsed.program();
        final var first = measure(source, before, options);
        final var details = new ArrayList<String>();
        final var result = localSize == null ? AsmSourceOptimizer.optimize(source, options, target, format, output,
                program -> AsmOptimizer.optimize(program, goal, cpu, format))
                : AsmSourceSizeSearch.run(this, source, parsed, first, details);
        final var candidate = result.file().orElseThrow(() -> new IOException("No safe output: " + result.skipped()));
        final var bytes = candidate.bytes();
        final var reread = AsmSourceFile.decode(out, bytes, candidate.charset());
        final var rewritten = AsmPreprocessorVisitor.process(reread, options);
        protect(rewritten, out, out);
        final var after = AsmNasmParser.parse(rewritten.expansion(), target).program();
        // Relocation to another directory or command-line definitions must not reinterpret the output.
        final var intendedOptions = output == Output.EXPANDED ? new Options(Map.of(), List.of()) : options;
        final var intended = AsmPreprocessorVisitor.preprocess(candidate, intendedOptions);
        if (!intended.sameContent(rewritten.expansion()))
            throw new IOException("Output location or definitions change the expansion");
        final var last = measure(reread, after, options);
        if (output == Output.EXPANDED && !options.definitions().isEmpty())
            measure(reread, after, intendedOptions);
        if (localSize != null) {
            if (last.cost().bytes() > first.cost().bytes())
                throw new IOException("Local search increased the assembled payload");
            details.add("Code " + first.code() + " -> " + last.code() + ", data " + first.data() + " -> " + last.data());
        }
        final var verification = AsmVerification.check(before, after, new AsmFlow.Limits(1024, 128));
        final boolean changed = !Arrays.equals(source.bytes(), bytes);
        final boolean rejected = rejects(verification.verdict(), changed);
        if (strict) details.add("Strict verification: " + (rejected ? "save blocked" : "save allowed"));
        final var report = new Report(out, save, first.cost(), last.cost(), diff(source, reread),
                verification, result.skipped(), details);
        if (save) saveVerified(original, report, bytes, changed, replace);
        return report;
    }

    void saveVerified(final AsmPreprocessorVisitor.Unit original, final Report report, final byte[] bytes,
                      final boolean changed, final boolean replace) throws IOException {
        if (rejects(report.verification().verdict(), changed))
            throw new IOException("Rejected rewrite: " + report.verification().summary());
        for (final var entry : original.files().entrySet())
            if (!Arrays.equals(entry.getValue().bytes(), Files.readAllBytes(entry.getKey())))
                throw new IOException("Source changed during optimization: " + entry.getKey());
        if (!replace || changed) publish(report.destination(), bytes);
    }

    boolean rejects(final AsmVerification.Verdict verdict, final boolean changed) {
        return verdict == AsmVerification.Verdict.COUNTEREXAMPLE
                || strict && changed && verdict != AsmVerification.Verdict.PROVED;
    }

    private static void protect(final AsmPreprocessorVisitor.Unit unit, final Path main, final Path out)
            throws IOException {
        for (final var dependency : unit.files().keySet())
            if (!dependency.equals(main) && (out.equals(dependency)
                    || Files.exists(out) && Files.isSameFile(dependency, out)))
                throw new IOException("Cannot overwrite included file: " + dependency);
    }

    private static void publish(final Path destination, final byte[] bytes) throws IOException {
        final var stage = Files.createTempFile(destination.getParent(), ".agm-", ".tmp");
        try {
            Files.write(stage, bytes);
            if (!Arrays.equals(bytes, Files.readAllBytes(stage)))
                throw new IOException("Staged output differs from verified bytes");
            Files.move(stage, destination, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(stage);
        }
    }

    record Measurement(Cost cost, long code) {
        long data() { return cost.bytes() - code; }
    }

    Measurement measure(final AsmSourceFile file, final AsmProgramNode program, final Options config)
            throws IOException {
        final var temp = Files.createTempDirectory("agm-assemble-");
        final var asm = temp.resolve("module.asm");
        final var obj = temp.resolve("module.obj");
        try {
            Files.write(asm, file.bytes());
            final var args = new ArrayList<>(List.of(System.getenv().getOrDefault("NASM_EXE", "nasm"),
                    "-Werror", "-Wno-error=label-orphan", "-f", format.format(),
                    "--bits", Integer.toString(target.mode().defaultAddressSize().bits())));
            config.definitions().forEach((key, value) -> args.add("-D" + key + "=" + value));
            for (final var path : config.includePaths()) args.add("-I" + path.toAbsolutePath() + File.separator);
            args.addAll(List.of("-o", obj.toString(), asm.toString()));
            final var builder = new ProcessBuilder(args).directory(file.path().getParent().toFile())
                    .redirectErrorStream(true);
            builder.environment().remove("NASMENV");
            final var process = builder.start();
            try {
                final var message = new String(process.getInputStream().readAllBytes());
                if (process.waitFor() != 0)
                    throw new IOException("NASM failed for " + file.path() + "\n"
                            + message.replace(asm.toString(), file.path().toString()));
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("NASM interrupted", interrupted);
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
            final var cost = new Cost(AsmInstructionSize.payload(obj, format), AsmScheduler.estimate(program, cpu));
            long code = 0;
            if (localSize != null) {
                final var b = java.nio.ByteBuffer.wrap(Files.readAllBytes(obj)).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < Short.toUnsignedInt(b.getShort(2)); i++) {
                    final int h = 20 + i * 40;
                    if ((b.getInt(h + 36) & 0x20) != 0 && b.getInt(h + 20) != 0)
                        code += Integer.toUnsignedLong(b.getInt(h + 16));
                }
            }
            return new Measurement(cost, code);
        } finally {
            Files.deleteIfExists(obj);
            Files.deleteIfExists(asm);
            Files.deleteIfExists(temp);
        }
    }

    /** A single unified hunk bounded by the common prefix and suffix. */
    private static String diff(final AsmSourceFile before, final AsmSourceFile after) {
        if (before.text().equals(after.text())) return "";
        final var a = lines(before.text());
        final var b = lines(after.text());
        int start = 0;
        int left = a.size();
        int right = b.size();
        while (start < Math.min(left, right) && a.get(start).equals(b.get(start))) start++;
        while (left > start && right > start && a.get(left - 1).equals(b.get(right - 1))) {
            left--;
            right--;
        }
        final var result = new StringBuilder("--- ").append(before.path()).append("\n+++ ").append(after.path());
        result.append("\n@@ -").append(left == start ? start : start + 1).append(',').append(left - start)
                .append(" +").append(right == start ? start : start + 1).append(',').append(right - start).append(" @@\n");
        append(result, a.subList(start, left), '-');
        append(result, b.subList(start, right), '+');
        return result.toString();
    }

    private static List<String> lines(final String text) {
        return text.isEmpty() ? List.of() : Arrays.asList(text.split("(?<=\\n)|(?<=\\r)(?!\\n)"));
    }

    private static void append(final StringBuilder result, final List<String> lines, final char prefix) {
        for (final var line : lines) {
            result.append(prefix).append(line);
            if (!line.endsWith("\n") && !line.endsWith("\r")) result.append("\n\\ No newline at end of file\n");
        }
    }
}

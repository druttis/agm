package org.dru.agm.asm.source;

import org.dru.agm.asm.ast.AsmProgramNode;
import org.dru.agm.asm.codegen.nasm.AsmNasmWriterVisitor;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.verification.AsmVerification;
import org.dru.agm.asm.x86.AsmTarget;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static org.dru.agm.asm.codegen.nasm.AsmNasmFormat.WIN32;
import static org.dru.agm.asm.optimization.AsmOptimizationGoal.COMPRESSED_SIZE;

/** Win32 link-only search. Keep the actual winning bytes, including in the event of a tie. */
final class AsmCrinklerCli {
    private record Candidate(String name, AsmProgramNode program, String proof) {}
    private record Build(String name, String source, byte[] image) {}

    private AsmCrinklerCli() {}

    private static Path file(final Path path) {
        if (!Files.isRegularFile(path)) throw new IllegalArgumentException("Missing file: " + path);
        return path.toAbsolutePath().normalize();
    }

    private static List<Path> libraries(final List<Path> supplied) throws IOException {
        if (!supplied.isEmpty()) return supplied.stream().map(AsmCrinklerCli::file).toList();
        final var override = System.getenv("AGM_SDK_X86");
        Path sdk = override == null ? null : Path.of(override);
        if (sdk == null && System.getenv("ProgramFiles(x86)") != null) {
            final var root = Path.of(System.getenv("ProgramFiles(x86)"), "Windows Kits", "10", "Lib");
            if (Files.isDirectory(root)) {
                try (final var versions = Files.list(root)) {
                    sdk = versions.map(v -> v.resolve("um/x86"))
                            .filter(v -> Files.isRegularFile(v.resolve("kernel32.lib")))
                            .max(Comparator.naturalOrder()).orElse(null);
                }
            }
        }
        if (sdk == null) return List.of();
        return List.of(sdk.resolve("kernel32.lib"), sdk.resolve("user32.lib"), sdk.resolve("winmm.lib"))
                .stream().filter(Files::isRegularFile).toList();
    }

    private static List<Candidate> shortlist(final AsmProgramNode program, final AsmCompressedSize.Options options,
                                              final AsmLocalSize.Contract contract, final boolean strict,
                                              final PrintStream out) {
        final var ranking = AsmCompressedSize.rank(program, WIN32, COMPRESSED_SIZE, options);
        final var search = ranking.search();
        final var result = new ArrayList<Candidate>();
        for (final var estimate : ranking.estimates()) {
            final var name = estimate.source();
            result.add(new Candidate(name, ranking.programs().get(name), name.equals("original") ? "reference" : "module"));
        }
        int tried = search.trials().size();
        if (result.size() == 1) out.println("Module search: " + search.reason());
        if (!strict && contract != null && tried < options.candidates() && result.size() < options.maxRuns()) {
            out.println("Local search: relocatable code, no code inspection, " + contract);
            final var seen = new HashSet<String>();
            for (final var c : result) seen.add(AsmNasmWriterVisitor.generate(c.program(), WIN32));
            for (final var trial : AsmLocalSize.analyze(program, contract)) {
                if (tried >= options.candidates() || result.size() >= options.maxRuns()) break;
                tried++;
                if (trial.verdict() != AsmVerification.Verdict.PROVED) {
                    out.println("Skipped " + trial.rule() + " " + trial.verdict() + " " + trial.reason());
                    continue;
                }
                if (seen.add(AsmNasmWriterVisitor.generate(trial.candidate(), WIN32)))
                    result.add(new Candidate("local/" + trial.rule() + "-" + tried, trial.candidate(), "local"));
            }
        }
        out.println("COMPRESSED_SIZE candidates=" + tried + "/" + options.candidates()
                + " link-budget=" + options.maxRuns() + " execution=disabled");
        return result;
    }

    static void run(final Path input, final Path destination, final boolean preview, final AsmTarget target,
                    final AsmPreprocessorVisitor.Options config, final AsmLocalSize.Contract contract,
                    final boolean strict, final Map<String, String> flags, final List<Path> supplied,
                    final PrintStream out) throws IOException {
        if (!flags.containsKey("--crinkler") || !flags.containsKey("--startup"))
            throw new IllegalArgumentException("compressed-size requires --crinkler and --startup");
        final var options = new AsmCompressedSize.Options(Integer.parseInt(flags.getOrDefault("--candidates", "32")),
                Integer.parseInt(flags.getOrDefault("--budget", "12")));
        final var linker = file(Path.of(flags.get("--crinkler")));
        final var startup = file(Path.of(flags.get("--startup")));
        final var entry = flags.getOrDefault("--entry", "start");
        final var libs = libraries(supplied);
        final var path = file(input);
        final var output = (destination == null ? AsmFileOptimizer.sibling(path) : destination).toAbsolutePath().normalize();
        final var suffix = output.toString().toLowerCase(Locale.ROOT);
        if (!suffix.endsWith(".asm") && !suffix.endsWith(".exe") || Files.isSymbolicLink(output)
                || Files.isDirectory(output) || !Files.isDirectory(output.getParent()))
            throw new IOException("Expected a separate .asm or .exe destination: " + output);
        final var source = AsmSourceFile.read(path, config.fallback());
        final var unit = AsmPreprocessorVisitor.process(source, config);
        final var dependencies = new HashSet<>(unit.files().keySet());
        dependencies.addAll(libs);
        dependencies.add(linker);
        dependencies.add(startup);
        for (final var dependency : dependencies)
            if (Files.exists(output) && Files.isSameFile(output, dependency))
                throw new IOException("Cannot overwrite input: " + dependency);
        final var program = AsmNasmParser.parse(unit.expansion(), target).program();
        final var assembler = new AsmFileOptimizer(target, WIN32, config, AsmSourceOptimizer.Output.EXPANDED,
                AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE);
        final long originalSize = assembler.measure(source, program, config).cost().bytes();
        final var candidates = shortlist(program, options, contract, strict, out);
        out.println("Original code + data=" + originalSize + " bytes before linking");
        Build best = null;
        int builds = 0;
        int baseline = 0;
        for (final var candidate : candidates) {
            if (builds == options.maxRuns()) break;
            final var text = AsmNasmWriterVisitor.generate(candidate.program(), WIN32);
            final byte[] image;
            try {
                final var file = AsmSourceFile.parse(output, text);
                final var parsed = AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), target);
                if (!AsmNasmWriterVisitor.generate(parsed.program(), WIN32).equals(text))
                    throw new IOException("Reparse changed candidate " + candidate.name());
                if (best == null && AsmInstructionSize.measurePayload(parsed.program(), WIN32).bytes() != originalSize)
                    throw new IOException("Regeneration changed the baseline size");
                builds++;
                image = AsmLinkedSize.packWin32(text, linker, startup, entry, libs);
            } catch (final IOException | IllegalArgumentException failure) {
                if (best == null || Thread.currentThread().isInterrupted()) throw failure;
                out.println("Skipped " + candidate.name() + " " + failure.getMessage());
                continue;
            }
            out.println(candidate.name() + " packed=" + image.length + " proof=" + candidate.proof());
            if (best == null) baseline = image.length;
            if (best == null || image.length < best.image().length) best = new Build(candidate.name(), text, image);
        }
        if (best == null) throw new IOException("No baseline linked");
        if (!preview) {
            for (final var dependency : unit.files().entrySet())
                if (!Arrays.equals(dependency.getValue().bytes(), Files.readAllBytes(dependency.getKey())))
                    throw new IOException("Source changed during search: " + dependency.getKey());
            AsmFileOptimizer.publish(output, suffix.endsWith(".exe") ? best.image() : best.source().getBytes(StandardCharsets.UTF_8));
        }
        out.println((preview ? "Preview " : "Saved ") + output + " selected=" + best.name() + " links=" + builds
                + " packed=" + baseline + " -> " + best.image().length + " saved=" + (baseline - best.image().length) + " bytes");
    }
}

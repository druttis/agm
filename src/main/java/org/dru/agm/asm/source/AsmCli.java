package org.dru.agm.asm.source;

import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.source.AsmSourceOptimizer.Output;
import org.dru.agm.asm.x86.*;

import java.io.*;
import java.nio.file.Path;
import java.util.*;

public final class AsmCli {
    private static final String HELP = """
            agm --project PROJECT.agm (--preview | -o NEW_DIRECTORY)
            agm INPUT.asm [-o OUTPUT.asm | --in-place] [--preview]
                --bits 16|32|64              default 32
                --format bin|win32|win64     default from bits
                --features x87,mmx,sse,sse2,sse3,cmov,sse41,avx,avx2,bmi1,xsave,threednow
                -D NAME[=VALUE]              repeatable
                -I DIRECTORY                 repeatable
                --output-mode preserve|expanded
                --goal size|speed|balanced|compressed-size
                --crinkler PATH --startup FILE.obj   compressed-size, Win32 only
                --candidates N --budget N   defaults 32 trials, 12 links including baseline
                --entry NAME                default start
                --library FILE.lib          repeatable, replaces automatic Windows SDK libraries
            Compressed-size links without executing the program, including in preview.
            Output is expanded ASM by default. Use -o FILE.exe for the smallest linked file.
                --cpu skylake|zen5
                --strict                    require whole-program proof before saving changed bytes
                --relocatable-code          local SIZE, Win32/Win64, symbolic entries and no code inspection
                --readable-test-words       ordinary stable nonwrapping RAM, no faults or MMIO
                --volatile-return-flags     no caller observes arithmetic flags on return
                --x87-depth 0..8            valid x87 slots, masked exceptions, status unobserved
            Defaults: preserve, balanced, skylake, separate INPUT.optimized.asm.
            """;

    private AsmCli() {}

    public static void main(final String[] args) {
        final int status = run(args, System.out, System.err);
        if (status != 0) System.exit(status);
    }

    private static String value(final Deque<String> args, final String option) {
        if (args.isEmpty() || args.getFirst().isBlank() || args.getFirst().startsWith("-"))
            throw new IllegalArgumentException("Missing value for " + option);
        return args.removeFirst();
    }

    private static String upper(final String text) {
        return text.toUpperCase(Locale.ROOT);
    }

    static int run(final String[] arguments, final PrintStream out, final PrintStream err) {
        final var args = new ArrayDeque<>(List.of(arguments));
        if (args.contains("--help") || args.contains("-h")) {
            out.print(HELP);
            return 0;
        }
        try {
            if ("--project".equals(args.peekFirst())) {
                args.removeFirst();
                final var project = Path.of(value(args, "--project"));
                final var action = args.pollFirst();
                final AsmProjectOptimizer.Report batch;
                if ("--preview".equals(action) && args.isEmpty())
                    batch = AsmProjectOptimizer.preview(project);
                else if (("-o".equals(action) || "--output".equals(action)) && args.size() == 1)
                    batch = AsmProjectOptimizer.save(project, Path.of(value(args, action)));
                else throw new IllegalArgumentException(HELP);
                out.println(batch.summary());
                return 0;
            }
            Path input = null;
            Path destination = null;
            boolean preview = false;
            boolean strict = false;
            boolean replace = false;
            boolean relocatable = false;
            boolean readable = false;
            boolean volatileFlags = false;
            int depth = -1;
            AsmMode mode = null;
            AsmNasmFormat format = null;
            var goal = AsmOptimizationGoal.BALANCED;
            var cpu = AsmProcessor.SKYLAKE;
            Output output = null;
            final var compression = new LinkedHashMap<String, String>();
            final var libraries = new ArrayList<Path>();
            final var features = EnumSet.noneOf(AsmFeature.class);
            final var definitions = new LinkedHashMap<String, String>();
            final var paths = new ArrayList<Path>();
            while (!args.isEmpty()) {
                final var option = args.removeFirst();
                switch (option) {
                    case "--relocatable-code" -> relocatable = true;
                    case "--readable-test-words" -> readable = true;
                    case "--volatile-return-flags" -> volatileFlags = true;
                    case "--x87-depth" -> depth = Integer.parseInt(value(args, option));
                    case "--preview" -> preview = true;
                    case "--strict" -> strict = true;
                    case "--in-place" -> replace = true;
                    case "-o", "--output" -> {
                        if (destination != null) throw new IllegalArgumentException("Duplicate output");
                        destination = Path.of(value(args, option));
                    }
                    case "--bits" -> mode = AsmMode.valueOf("BITS" + value(args, option));
                    case "--format" -> format = AsmNasmFormat.valueOf(upper(value(args, option)));
                    case "--output-mode" -> output = Output.valueOf(upper(value(args, option)));
                    case "--goal" -> goal = AsmOptimizationGoal.valueOf(upper(value(args, option)).replace('-', '_'));
                    case "--crinkler", "--startup", "--entry", "--budget", "--candidates" -> {
                        if (compression.putIfAbsent(option, value(args, option)) != null)
                            throw new IllegalArgumentException("Duplicate " + option);
                    }
                    case "--library" -> libraries.add(Path.of(value(args, option)));
                    case "--cpu" -> cpu = AsmProcessor.valueOf(upper(value(args, option)));
                    case "--features" -> {
                        for (final var name : value(args, option).split(",", -1))
                            features.add(AsmFeature.valueOf(upper(name.strip())));
                    }
                    case "-I", "--include" -> paths.add(Path.of(value(args, option)));
                    case "-D", "--define" -> {
                        final var pair = value(args, option).split("=", 2);
                        if (definitions.putIfAbsent(pair[0], pair.length == 1 ? "1" : pair[1]) != null)
                            throw new IllegalArgumentException("Duplicate definition " + pair[0]);
                    }
                    default -> {
                        if (option.length() > 2 && (option.startsWith("-I") || option.startsWith("-D"))) {
                            args.addFirst(option.substring(2));
                            args.addFirst(option.substring(0, 2));
                        } else {
                            if (input != null || option.startsWith("-"))
                                throw new IllegalArgumentException("Unexpected argument " + option);
                            input = Path.of(option);
                        }
                    }
                }
            }
            if (input == null || replace && destination != null) throw new IllegalArgumentException(HELP);
            if (mode == null) mode = format == AsmNasmFormat.WIN64 ? AsmMode.BITS64 : AsmMode.BITS32;
            if (format == null) format = switch (mode) {
                case BITS16 -> AsmNasmFormat.BIN;
                case BITS32 -> AsmNasmFormat.WIN32;
                case BITS64 -> AsmNasmFormat.WIN64;
            };
            if (!relocatable && (readable || volatileFlags || depth >= 0))
                throw new IllegalArgumentException("Local contracts require --relocatable-code");
            final var target = new AsmTarget(mode, features);
            final var options = new AsmPreprocessorVisitor.Options(definitions, paths);
            final var contract = relocatable ? new AsmLocalSize.Contract(readable, volatileFlags, depth) : null;
            if (goal == AsmOptimizationGoal.COMPRESSED_SIZE) {
                if (format != AsmNasmFormat.WIN32 || mode != AsmMode.BITS32 || replace || output == Output.PRESERVE)
                    throw new IllegalArgumentException("compressed-size requires Win32, expanded output and a separate file");
                AsmCrinklerCli.run(input, destination, preview, target, options, contract, strict, compression, libraries, out);
                return 0;
            }
            if (!compression.isEmpty() || !libraries.isEmpty())
                throw new IllegalArgumentException("Crinkler options require --goal compressed-size");
            final var optimizer = new AsmFileOptimizer(target, format, options,
                    output == null ? Output.PRESERVE : output, goal, cpu, contract, strict);
            final AsmFileOptimizer.Report report;
            if (replace)
                report = preview ? optimizer.previewReplacement(input) : optimizer.replaceOriginal(input);
            else
                report = preview ? optimizer.preview(input, destination) : optimizer.save(input, destination);
            out.println(report.summary());
            return report.verification().counterexample().isPresent() ? 1 : 0;
        } catch (final IOException | IllegalArgumentException | IllegalStateException | UncheckedIOException e) {
            err.println("agm: " + e.getMessage());
            return 1;
        }
    }
}

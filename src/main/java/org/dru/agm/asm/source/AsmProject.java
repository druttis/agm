package org.dru.agm.asm.source;

import org.dru.agm.asm.codegen.nasm.AsmNasmFormat;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.x86.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** One COFF target. Module order is link order, all paths relative to the manifest. */
public record AsmProject(List<Path> modules, List<Path> includes, Map<String, String> definitions,
                         Set<String> imports, AsmTarget target, AsmNasmFormat format,
                         AsmOptimizationGoal goal, AsmProcessor cpu, boolean strict, boolean relocatable) {
    public AsmProject {
        modules = List.copyOf(modules);
        includes = List.copyOf(includes);
        definitions = Map.copyOf(definitions);
        imports = Set.copyOf(imports);
        if (modules.isEmpty() || new HashSet<>(modules).size() != modules.size())
            throw new IllegalArgumentException("Expected distinct modules in link order");
        for (final var path : modules) relative(path);
        for (final var path : includes) relative(path);
        if (format == AsmNasmFormat.BIN || !format.supports(target.mode()))
            throw new IllegalArgumentException("A project requires matching Win32 or Win64 objects");
        goal.requireObjectGoal();
        if (relocatable && goal != AsmOptimizationGoal.SIZE)
            throw new IllegalArgumentException("Relocatable code requires SIZE");
    }

    private static Path relative(final Path path) {
        if (path.getRoot() != null || path.normalize().startsWith("..") || !path.equals(path.normalize()))
            throw new IllegalArgumentException("Expected project-relative path: " + path);
        return path;
    }

    static AsmProject parse(final String text) {
        final var modules = new ArrayList<Path>();
        final var includes = new ArrayList<Path>();
        final var definitions = new LinkedHashMap<String, String>();
        final var imports = new LinkedHashSet<String>();
        final var features = EnumSet.noneOf(AsmFeature.class);
        final var single = new HashSet<String>();
        var format = AsmNasmFormat.WIN32;
        var goal = AsmOptimizationGoal.SIZE;
        var cpu = AsmProcessor.SKYLAKE;
        int line = 0;
        for (final var raw : text.lines().toList()) {
            line++;
            final var entry = raw.strip();
            if (entry.isEmpty() || entry.startsWith("#")) continue;
            final var parts = entry.split("\\s+", 2);
            final var key = parts[0];
            final boolean flag = key.equals("strict") || key.equals("relocatable-code");
            if (flag != (parts.length == 1) || !Set.of("module", "include", "define", "import").contains(key)
                    && !single.add(key))
                throw new IllegalArgumentException("Invalid or repeated directive at line " + line + ": " + entry);
            final var value = flag ? "" : parts[1];
            final var upper = value.toUpperCase(Locale.ROOT);
            switch (key) {
                case "module" -> modules.add(Path.of(value).normalize());
                case "include" -> includes.add(Path.of(value).normalize());
                case "define" -> {
                    final var pair = value.split("=", 2);
                    if (pair[0].isBlank() || definitions.putIfAbsent(pair[0], pair.length == 1 ? "1" : pair[1]) != null)
                        throw new IllegalArgumentException("Invalid or duplicate definition: " + value);
                }
                case "import" -> imports.add(value);
                case "format" -> format = AsmNasmFormat.valueOf(upper);
                case "features" -> {
                    for (final var item : upper.split(",", -1)) features.add(AsmFeature.valueOf(item.strip()));
                }
                case "goal" -> goal = AsmOptimizationGoal.valueOf(upper);
                case "cpu" -> cpu = AsmProcessor.valueOf(upper);
                case "strict", "relocatable-code" -> { }
                default -> throw new IllegalArgumentException("Unknown project directive at line " + line + ": " + key);
            }
        }
        final var mode = format == AsmNasmFormat.WIN64 ? AsmMode.BITS64 : AsmMode.BITS32;
        return new AsmProject(modules, includes, definitions, imports, new AsmTarget(mode, features),
                format, goal, cpu, single.contains("strict"), single.contains("relocatable-code"));
    }

    public static AsmProject read(final Path manifest) throws IOException {
        return parse(Files.readString(manifest));
    }

    AsmFileOptimizer optimizer(final Path root) {
        final var options = new AsmPreprocessorVisitor.Options(definitions, includes.stream().map(root::resolve).toList());
        return new AsmFileOptimizer(target, format, options, AsmSourceOptimizer.Output.PRESERVE, goal, cpu,
                relocatable ? new AsmLocalSize.Contract(false, false, -1) : null, strict);
    }
}

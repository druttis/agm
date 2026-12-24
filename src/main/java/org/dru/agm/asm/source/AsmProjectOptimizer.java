package org.dru.agm.asm.source;

import org.dru.agm.asm.module.AsmBinding;
import org.dru.agm.asm.validation.AsmValidationVisitor;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Resolves module interfaces and publishes a complete source tree in one directory move. */
public final class AsmProjectOptimizer {
    private AsmProjectOptimizer() {}

    public record Module(Path path, long before, long after, String verdict, String diff) {}

    public record Report(List<Module> modules, Map<String, Path> providers, Path destination) {
        public Report {
            modules = List.copyOf(modules);
            providers = Map.copyOf(providers);
        }

        public long before() { return modules.stream().mapToLong(Module::before).sum(); }
        public long after() { return modules.stream().mapToLong(Module::after).sum(); }

        public String summary() {
            final var result = new StringBuilder();
            for (final var module : modules) {
                result.append(module.path()).append(": ").append(module.before()).append(" -> ")
                        .append(module.after()).append(" bytes, ").append(module.verdict()).append('\n');
                if (!module.diff().isEmpty()) result.append(module.diff()).append('\n');
            }
            result.append("Total: ").append(before()).append(" -> ").append(after()).append(" bytes before linking");
            if (destination != null) result.append("\nSaved: ").append(destination);
            return result.toString();
        }
    }

    public static Report preview(final Path manifest) throws IOException {
        return run(manifest, null);
    }

    public static Report save(final Path manifest, final Path destination) throws IOException {
        return run(manifest, Objects.requireNonNull(destination).toAbsolutePath().normalize());
    }

    private record Interface(Map<String, AsmBinding> symbols, AsmPreprocessorVisitor.Unit unit) {}

    private static Interface inspect(final Path root, final Path path, final AsmFileOptimizer optimizer)
            throws IOException {
        final var unit = AsmPreprocessorVisitor.process(AsmSourceFile.read(root.resolve(path)), optimizer.options());
        for (final var file : unit.files().keySet())
            if (!file.startsWith(root) || !file.toRealPath().startsWith(root))
                throw new IOException("Dependency outside project: " + file);
        final var program = AsmNasmParser.parse(unit.expansion(), optimizer.target()).program();
        AsmValidationVisitor.validate(program);
        final var symbols = new LinkedHashMap<String, AsmBinding>();
        for (final var symbol : program.symbols().symbols().values())
            if (symbol.binding() != AsmBinding.LOCAL) symbols.put(symbol.name(), symbol.binding());
        return new Interface(symbols, unit);
    }

    private static Report run(final Path manifest, final Path destination) throws IOException {
        final var config = manifest.toRealPath();
        final var root = config.getParent();
        final var bytes = Files.readAllBytes(config);
        final var project = AsmProject.parse(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        if (destination != null && Files.exists(destination, LinkOption.NOFOLLOW_LINKS))
            throw new FileAlreadyExistsException(destination.toString());
        final var optimizer = project.optimizer(root);
        final var modules = new LinkedHashMap<Path, Interface>();
        final var providers = new LinkedHashMap<String, Path>();
        final var sources = new LinkedHashMap<Path, byte[]>();
        sources.put(config.getFileName(), bytes);
        for (final var path : project.modules()) {
            if (path.equals(config.getFileName())) throw new IOException("Manifest is not a module");
            final var info = inspect(root, path, optimizer);
            modules.put(path, info);
            for (final var entry : info.unit().files().entrySet()) {
                final var relative = root.relativize(entry.getKey());
                if (!relative.equals(path) && project.modules().contains(relative))
                    throw new IOException("Module also used as include: " + relative);
                final var content = entry.getValue().bytes();
                final var previous = sources.putIfAbsent(relative, content);
                if (previous != null && !Arrays.equals(previous, content))
                    throw new IOException("Inconsistent source: " + relative);
            }
            for (final var symbol : info.symbols().entrySet()) {
                if (symbol.getValue() != AsmBinding.GLOBAL) continue;
                final var name = symbol.getKey();
                final var other = providers.putIfAbsent(name, path);
                if (other != null || project.imports().contains(name))
                    throw new IOException("Duplicate global " + name + " in " + path + " and "
                            + (other == null ? "imports" : other));
            }
        }
        for (final var module : modules.entrySet())
            for (final var symbol : module.getValue().symbols().entrySet())
                if (symbol.getValue() == AsmBinding.EXTERN && !providers.containsKey(symbol.getKey())
                        && !project.imports().contains(symbol.getKey()))
                    throw new IOException("Unresolved external " + symbol.getKey() + " in " + module.getKey());

        final var stage = destination == null ? Files.createTempDirectory("agm-project-").toRealPath()
                : Files.createTempDirectory(destination.getParent(), ".agm-project-").toRealPath();
        boolean published = false;
        try {
            for (final var file : sources.entrySet()) {
                final var copy = stage.resolve(file.getKey());
                Files.createDirectories(copy.getParent());
                Files.write(copy, file.getValue(), StandardOpenOption.CREATE_NEW);
            }
            final var batch = project.optimizer(stage);
            final var reports = new ArrayList<Module>();
            for (final var path : project.modules()) {
                final var original = modules.get(path);
                final var copy = inspect(stage, path, batch);
                if (!original.unit().expansion().sameContent(copy.unit().expansion()))
                    throw new IOException("Project relocation changed expansion: " + path);
                final var file = stage.resolve(path);
                final var result = batch.replaceOriginal(file);
                if (!original.symbols().equals(inspect(stage, path, batch).symbols()))
                    throw new IOException("Changed module interface: " + path);
                reports.add(new Module(path, result.before().bytes(), result.after().bytes(),
                        result.verification().verdict().name(), result.diff().replace(file.toString(), path.toString())));
            }
            final var report = new Report(reports, providers, destination);
            if (destination != null) {
                for (final var file : sources.entrySet())
                    if (!Arrays.equals(file.getValue(), Files.readAllBytes(root.resolve(file.getKey()))))
                        throw new IOException("Source changed during optimization: " + file.getKey());
                Files.move(stage, destination);
                published = true;
            }
            return report;
        } finally {
            if (!published) {
                try (final var paths = Files.walk(stage)) {
                    for (final var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                }
            }
        }
    }
}

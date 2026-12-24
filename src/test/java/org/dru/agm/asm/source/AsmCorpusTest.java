package org.dru.agm.asm.source;

import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.operand.AsmMemory;
import org.dru.agm.asm.optimization.*;
import org.dru.agm.asm.validation.AsmValidationVisitor;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.*;

import static org.junit.jupiter.api.Assertions.*;

/** Read and assemble only. Never link or execute corpus inputs. */
@Tag("optional")
class AsmCorpusTest {
    // Measure explicit disp8 truncation in a separate BIN copy. Never relax -Werror for preview.
    private static Path explicitOffsets(final AsmProgramNode program, final Path dir, final byte[] raw) throws Exception {
        final var offsets = new LinkedHashMap<AsmMemory, Long>();
        final var visitor = new AsmRewriterVisitor<Void>() {
            @Override
            public AsmNode visitInstructionNode(final AsmInstructionNode node, final Void context) {
                return node.withOperands(node.operands().stream().map(op -> {
                    if (!(op instanceof AsmMemory m) || !m.disp8()) return op;
                    final long offset = offsets.computeIfAbsent(m, key -> 0L);
                    return new AsmMemory(m.size(), m.addressSize(), m.base(), m.index(), m.scale(),
                            offset, null, null, true);
                }).toList());
            }
        };
        visitor.visitProgramNode(program, null);
        assertFalse(offsets.isEmpty());
        final var probe = new StringBuilder(AsmNasmWriterVisitor.generate(program, AsmNasmFormat.BIN));
        for (final var m : offsets.keySet()) {
            probe.append("\ndw $").append(m.symbol().name());
            if (m.subtract() != null) probe.append("-$").append(m.subtract().name());
            probe.append(" + ").append(m.displacement()).append('\n');
        }
        final var options = new AsmPreprocessorVisitor.Options(Map.of(), List.of());
        final var input = Files.writeString(dir.resolve("probe.asm"), probe);
        assemble(input, dir.resolve("probe"), AsmNasmFormat.BIN, options, false);
        final var bytes = Files.readAllBytes(dir.resolve("probe/module.obj"));
        assertEquals(raw.length + 2 * offsets.size(), bytes.length);
        assertArrayEquals(raw, Arrays.copyOf(bytes, raw.length));
        int pos = raw.length;
        for (final var entry : offsets.entrySet()) {
            final int value = (bytes[pos++] & 255) | (bytes[pos++] << 8);
            entry.setValue((long) (byte) value);
        }
        final var result = Files.writeString(dir.resolve("explicit.asm"),
                AsmNasmWriterVisitor.generate(visitor.visitProgramNode(program, null), AsmNasmFormat.BIN));
        assertEquals("OK", assemble(result, dir.resolve("checked"), AsmNasmFormat.BIN, options, true));
        assertArrayEquals(raw, Files.readAllBytes(dir.resolve("checked/module.obj")));
        return result;
    }

    private static String assemble(final Path input, final Path dir, final AsmNasmFormat format,
                                   final AsmPreprocessorVisitor.Options options, final boolean strict) throws Exception {
        Files.createDirectories(dir);
        final var command = new ArrayList<>(List.of(System.getenv().getOrDefault("NASM_EXE", "nasm"),
                "-f", format.format(), "-o", "module.obj"));
        if (strict) command.addAll(List.of("-Werror", "-Wno-error=label-orphan"));
        options.definitions().forEach((key, value) -> command.add("-D" + key + "=" + value));
        for (final var path : options.includePaths()) command.add("-I" + path + File.separator);
        command.add(input.toAbsolutePath().toString());
        final var log = dir.resolve("nasm.log");
        final var builder = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile());
        builder.environment().remove("NASMENV");
        final var process = builder.start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS)) throw new IOException("NASM timeout");
            final var message = Files.readString(log);
            if (process.exitValue() != 0 && !strict) throw new IOException(message);
            return process.exitValue() == 0 ? "OK" : message.lines().filter(l -> l.contains("error:"))
                    .findFirst().orElse("NASM failed");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static String compare(final Path original, final Path dir, final AsmNasmFormat format,
                                  final String text) throws Exception {
        Files.createDirectories(dir);
        final var input = dir.resolve("generated.asm");
        Files.writeString(input, text);
        try {
            assemble(input, dir, format, new AsmPreprocessorVisitor.Options(Map.of(), List.of()), false);
            if (format == AsmNasmFormat.BIN)
                assertEquals(-1, Files.mismatch(original.resolve("module.obj"), dir.resolve("module.obj")));
            else AsmKlangTest.compare(original, dir, true);
            return "OK";
        } catch (final AssertionError | IOException e) {
            return "DIFF " + e.getMessage().lines().findFirst().orElse("unknown");
        }
    }

    private static int packedSize(final byte[] input) throws IOException {
        final var output = new ByteArrayOutputStream();
        try (final var compressor = new Deflater(Deflater.BEST_COMPRESSION, true);
             final var stream = new DeflaterOutputStream(output, compressor)) {
            stream.write(input);
        }
        try (final var inflater = new Inflater(true);
             final var stream = new InflaterInputStream(new ByteArrayInputStream(
                     Arrays.copyOf(output.toByteArray(), output.size() + 1)), inflater)) {
            assertArrayEquals(input, stream.readAllBytes());
        }
        return output.size();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AGM_PROJECT_OBJECTS", matches = "1")
    void projectObjects() throws Exception {
        final var pointer = Path.of("build/project-objects.txt");
        Files.writeString(pointer, "incomplete");
        final var root = Files.createTempDirectory(Path.of("build"), "project-objects-");
        final var rows = new ArrayList<String>();
        final var format = AsmNasmFormat.WIN32;
        final var target = new AsmTarget(AsmMode.BITS32, EnumSet.allOf(AsmFeature.class));
        for (final var name : List.of("SDNA/sdna/main.asm", "SDNA/sdna/4klang.asm",
                "fluxerator/src/4klang.asm", "fluxerator/src/minirocket.asm")) {
            final boolean sdna = name.startsWith("SDNA/");
            final var base = Path.of(System.getenv(sdna ? "AGM_DEMOS" : "AGM_CORPUS")).toAbsolutePath();
            final var input = base.resolve(name);
            final var options = new AsmPreprocessorVisitor.Options(Map.of(),
                    sdna ? List.of(input.getParent()) : List.of(input.getParent(), base));
            final var dir = root.resolve(name);
            final var original = dir.resolve("original");
            assemble(input, original, format, options, false);
            final var expansion = AsmPreprocessorVisitor.preprocess(AsmSourceFile.read(input), options);
            final var program = AsmNasmParser.parse(expansion, target).program();
            AsmValidationVisitor.validate(program);
            final var experiments = new LinkedHashMap<String, AsmCompressedSize.Rules>();
            experiments.put("SIZE", AsmCompressedSize.Rules.ALL);
            for (final var rule : AsmCompressedSize.Rules.values())
                experiments.put(rule == AsmCompressedSize.Rules.ALL ? "COMPRESSED_SIZE" : rule.name(), rule);
            for (final var experiment : experiments.entrySet()) {
                final var label = experiment.getKey();
                final var goal = label.equals("SIZE") ? AsmOptimizationGoal.SIZE : AsmOptimizationGoal.COMPRESSED_SIZE;
                final var budget = new AsmCompressedSize.Options(24, 8, Set.of(), Optional.empty(),
                        Set.of(), false, experiment.getValue());
                final var ranking = AsmCompressedSize.rank(program, format, goal, budget);
                assertEquals("original", ranking.estimates().getFirst().path());
                int index = 0;
                for (final var estimate : ranking.estimates().stream().limit(budget.maxRuns()).toList()) {
                    final var variant = dir.resolve(label).resolve(Integer.toString(index++));
                    final var candidate = ranking.programs().get(estimate.source());
                    final var text = AsmNasmWriterVisitor.generate(candidate, format);
                    Files.createDirectories(variant);
                    final var source = Files.writeString(variant.resolve("generated.asm"), text);
                    assemble(source, variant, format, new AsmPreprocessorVisitor.Options(Map.of(), List.of()), false);
                    final var object = variant.resolve("module.obj");
                    assertEquals(estimate.bytes(), AsmInstructionSize.initializedBytes(object, format).length);
                    if (candidate == program) AsmKlangTest.compare(original, variant, true);
                    final var proof = candidate == program ? ranking.search().reason() : ranking.search().trials()
                            .stream().filter(t -> t.path().equals(estimate.source())).findFirst().orElseThrow()
                            .verification().toString();
                    rows.add(String.join("\t", name, label, estimate.path(), root.relativize(object).toString(),
                            proof.replaceAll("[\\r\\n\\t]+", " "), Long.toString(estimate.bytes())));
                }
            }
        }
        Files.write(root.resolve("objects.tsv"), rows);
        Files.writeString(pointer, root.getFileName().toString());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AGM_DEMOS", matches = ".+")
    void demos(@TempDir final Path temp) throws Exception {
        final var rows = measure(temp, "AGM_DEMOS", "demos");
        final var reference = new HashMap<>(Map.of("SDNA/sdna/main.asm", 6983,
                "SDNA/sdna/4klang.asm", 5719, "demo-sk8/tools/4klang/4klang.asm", 3201));
        for (final var line : rows.subList(1, rows.size())) {
            final var fields = line.split("\t");
            assertEquals(reference.remove(fields[0]), Integer.valueOf(fields[12]), line);
            assertEquals("OK", fields[5], line);
            assertEquals("OK", fields[6], line);
            assertEquals("OK", fields[7], line);
            assertNotEquals("-", fields[8], line);
            assertNotEquals("-", fields[16], line);
            assertEquals("-", fields[11], line);
        }
        assertTrue(reference.isEmpty(), reference.toString());
    }

    private static List<String> measure(final Path temp, final String variable, final String manifest) throws Exception {
        final var root = Path.of(System.getenv(variable)).toAbsolutePath().normalize();
        final var rows = new ArrayList<String>();
        rows.add("source\tNASM\twarningsAsErrors\tsourceBytes\tpreprocess\texpansionObject\tparseAndValidate\tastObject\tpreview\tverification\tpayload\tfirstIssue");
        rows.set(0, rows.getFirst() + "\trawBytes\tdeflateBytes\tsavedBytes\tmodelBits\tlocalBytes\tlocalRules\tlocalVerification\tlocalRejected\tstrictReason");
        for (final var line : Files.readAllLines(Path.of("scripts", manifest + ".txt"))) {
            if (line.startsWith("#")) continue;
            final var fields = line.split(" ", 2);
            final var mode = AsmMode.valueOf("BITS" + fields[0]);
            final var format = switch (mode) {
                case BITS16 -> AsmNasmFormat.BIN;
                case BITS32 -> AsmNasmFormat.WIN32;
                case BITS64 -> AsmNasmFormat.WIN64;
            };
            final var name = fields[1];
            final var input = root.resolve(name);
            final var dir = temp.resolve("" + rows.size());
            final var original = dir.resolve("original");
            final var defines = new LinkedHashMap<String, String>();
            final var includes = new ArrayList<>(List.of(input.getParent()));
            if (name.startsWith("libjpeg-turbo/")) {
                includes.addFirst(root.resolve("libjpeg-turbo/simd/nasm"));
                defines.put("WIN" + fields[0], "1");
                if (mode == AsmMode.BITS64) defines.put("__x86_64__", "1");
            }
            if (name.startsWith("fluxerator/")) includes.add(root);
            if (name.startsWith("demo-sk8/")) includes.add(root.resolve("demo-sk8/assets/music/output"));
            final var options = new AsmPreprocessorVisitor.Options(defines, includes);
            final var target = new AsmTarget(mode, EnumSet.allOf(AsmFeature.class));
            final var row = new String[21];
            Arrays.fill(row, "-");
            row[0] = name;
            row[1] = assemble(input, original, format, options, false);
            final var raw = AsmInstructionSize.initializedBytes(original.resolve("module.obj"), format);
            final int packed = packedSize(raw);
            row[12] = Integer.toString(raw.length);
            row[13] = Integer.toString(packed);
            row[14] = Integer.toString(raw.length - packed);
            row[15] = String.format(Locale.ROOT, "%.2f", AsmCompressionModel.bits(raw));
            row[2] = assemble(input, dir.resolve("strict"), format, options, true);
            if (format == AsmNasmFormat.BIN) {
                assertEquals(name.endsWith("/spkrtubi.asm") ? 293 : 256, Files.size(original.resolve("module.obj")));
                assertTrue(row[2].contains("number-overflow"), row[2]);
            }
            final var source = AsmSourceFile.read(input);
            assertArrayEquals(Files.readAllBytes(input), source.bytes(), name);
            row[3] = "OK";
            try {
                final var expansion = AsmPreprocessorVisitor.preprocess(source, options);
                row[4] = "OK";
                row[5] = compare(original, dir.resolve("expanded"), format, expansion.text());
                final var program = AsmNasmParser.parse(expansion, target).program();
                AsmValidationVisitor.validate(program);
                row[6] = "OK";
                row[7] = compare(original, dir.resolve("generated"), format, AsmNasmWriterVisitor.generate(program, format));
                final var optimizer = new AsmFileOptimizer(target, format, options, AsmSourceOptimizer.Output.PRESERVE,
                        AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE, null, true);
                final boolean bin = format == AsmNasmFormat.BIN;
                final var report = optimizer.preview(bin ? explicitOffsets(program, dir, raw) : input, null);
                assertEquals(raw.length, report.before().bytes(), name);
                row[8] = report.diff().isEmpty() ? "unchanged" : "changed";
                row[9] = report.verification().verdict().name();
                row[10] = report.before().bytes() + " -> " + report.after().bytes();
                if (!row[7].equals("OK")) row[11] = "AST object mismatch";
                if (!report.diff().isEmpty()) assertEquals("PROVED", row[9], name);
                row[20] = report.verification().reason();
                if (bin) {
                    row[11] = "Original number-overflow, measured byte-identical explicit disp8 copy";
                } else {
                    final var local = new AsmFileOptimizer(target, format, options, AsmSourceOptimizer.Output.PRESERVE,
                            AsmOptimizationGoal.SIZE, AsmProcessor.SKYLAKE, new AsmLocalSize.Contract(false, false, -1));
                    final var measured = local.preview(input, null);
                    if (name.startsWith("SDNA/")) {
                        for (final var pass : List.of(optimizer, local)) {
                            final var output = dir.resolve(pass == optimizer ? "strict.asm" : "local.asm");
                            final var saved = pass.save(input, output);
                            assertEquals((pass == optimizer ? report : measured).after(), saved.after());
                            final var assembled = dir.resolve(output.getFileName() + "-object");
                            assemble(output, assembled, format, options, false);
                            if (saved.diff().isEmpty()) {
                                assertEquals(-1L, Files.mismatch(input, output));
                                AsmKlangTest.compare(original, assembled);
                            } else {
                                assertTrue(saved.after().bytes() < raw.length, name);
                                assertEquals(saved.after().bytes(), AsmInstructionSize.initializedBytes(
                                        assembled.resolve("module.obj"), format).length);
                            }
                        }
                    }
                    assertEquals(raw.length, measured.before().bytes(), name);
                    assertTrue(measured.after().bytes() <= raw.length, name);
                    row[16] = Long.toString(measured.after().bytes());
                    row[17] = String.join(", ", measured.details().stream().filter(d -> d.contains(" total saved ")).toList());
                    row[18] = measured.verification().verdict().name();
                    row[19] = String.join(" | ", measured.skipped().stream()
                            .map(s -> s.span().file() + ":" + s.span().line() + " " + s.reason()).toList());
                }
            } catch (final IllegalArgumentException | IllegalStateException | IOException e) {
                row[11] = e.getMessage().strip().lines().limit(2).reduce("", (a, b) -> a + " " + b).strip();
            }
            rows.add(String.join("\t", Arrays.stream(row).map(s -> s.replace(root + File.separator, "")
                    .replaceAll("[\\r\\n\\t]+", " ")).toList()));
        }
        Files.write(Path.of("build", manifest + ".tsv"), rows);
        return rows;
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AGM_CORPUS", matches = ".+")
    void corpus(@TempDir final Path temp) throws Exception {
        final var rows = measure(temp, "AGM_CORPUS", "corpus38");
        final long preview = rows.stream().skip(1).filter(row -> !row.split("\t")[8].equals("-")).count();
        assertEquals(95, rows.size());
        assertEquals(94, preview, "Preview regression");
        for (final var line : rows.subList(1, rows.size())) {
            final var fields = line.split("\t");
            if (!fields[0].startsWith("tubiform/")) {
                assertTrue(fields[2].equals("OK") || fields[0].startsWith("x64-NASM-Practice/")
                        && fields[2].contains("implicit-abs-deprecated"), fields[2]);
                assertNotEquals("-", fields[16], line);
            } else {
                assertTrue(fields[2].contains("number-overflow"), fields[2]);
                assertEquals("unchanged", fields[8]);
                assertEquals("-", fields[16]);
            }
            for (int step = 3; step <= 7; step++)
                assertEquals("OK", fields[step], fields[0]);
        }
    }
}

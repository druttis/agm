package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.AsmControlFlow;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.module.AsmSectionFlag;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** NASM listing lengths in AST order. Total includes alignment and initialized data. */
public record AsmInstructionSize(long bytes, List<Integer> lengths) {
    private static final Pattern ROW = Pattern.compile("^\\s*(\\d+)\\s+[0-9A-Fa-f]+\\s+(\\S+)");
    private static final Pattern DIRECTIVE = Pattern.compile("    (?:alignb?|res\\w|d\\w) .*");

    public AsmInstructionSize {
        lengths = List.copyOf(lengths);
    }

    public static AsmInstructionSize measure(final AsmProgramNode program, final AsmNasmFormat format) {
        final var source = AsmNasmWriterVisitor.generate(program, format);
        return assemble(source, format, (output, listing, map) -> {
            final var lines = source.lines().toList();
            final int[] digits = new int[lines.size()];
            for (final var line : Files.readAllLines(listing)) {
                final var row = ROW.matcher(line);
                if (row.find())
                    digits[Integer.parseInt(row.group(1)) - 1] += row.group(2).replaceAll("[^0-9A-Fa-f]", "").length();
            }
            final var sizes = new ArrayList<Integer>();
            for (int i = 0; i < lines.size(); i++) {
                final var line = lines.get(i);
                if (!line.startsWith("    ") || DIRECTIVE.matcher(line).matches())
                    continue;
                if (digits[i] < 2 || digits[i] > 30 || digits[i] % 2 != 0)
                    throw new IOException("Unexpected NASM listing for " + line);
                sizes.add(digits[i] / 2);
            }
            if (sizes.size() != AsmControlFlow.build(program).sites().size())
                throw new IOException("NASM instruction count mismatch");
            return new AsmInstructionSize(payload(output, format), sizes);
        });
    }

    /** In-section alignment belongs to its section. Flat binaries can also have gaps between sections. */
    public record Payload(long code, long data, long padding) {
        public long bytes() { return code + data + padding; }
    }

    public static Payload measurePayload(final AsmProgramNode program, final AsmNasmFormat format) {
        final var source = AsmNasmWriterVisitor.generate(program, format);
        if (format != AsmNasmFormat.BIN)
            return assemble(source, format, (output, listing, map) -> coff(output));
        return assemble("[map sections code.map]\n" + source, format, (output, listing, map) -> {
            final var executable = new HashSet<String>();
            for (final var section : program.sections())
                if (section.section().flags().contains(AsmSectionFlag.EXECUTE))
                    executable.add(section.section().name());
            long code = 0;
            long data = 0;
            for (final var line : Files.readAllLines(map)) {
                final var fields = line.strip().split("\\s+");
                if (fields.length != 6 || !fields[4].equals("progbits")) continue;
                final long length = Long.parseUnsignedLong(fields[3], 16);
                if (executable.contains(fields[5])) code += length;
                else data += length;
            }
            final long total = Files.size(output);
            if (code + data > total || total > 0 && code + data == 0)
                throw new IOException("Unexpected NASM section map");
            return new Payload(code, data, total - code - data);
        });
    }

    private interface Reader<T> {
        T read(Path output, Path listing, Path map) throws IOException;
    }

    private static <T> T assemble(final String source, final AsmNasmFormat format, final Reader<T> reader) {
        try {
            final var dir = Files.createTempDirectory("agm-size-");
            final var map = dir.resolve("code.map");
            final var asm = dir.resolve("code.asm");
            final var listing = dir.resolve("code.lst");
            final var output = dir.resolve("code.obj");
            try {
                Files.writeString(asm, source);
                final var builder = new ProcessBuilder(System.getenv().getOrDefault("NASM_EXE", "nasm"),
                        "-Werror", "-f", format.format(), "-l", listing.toString(), "-o", output.toString(),
                        asm.toString()).directory(dir.toFile()).redirectErrorStream(true);
                builder.environment().remove("NASMENV");
                final var process = builder.start();
                final var message = new String(process.getInputStream().readAllBytes());
                if (process.waitFor() != 0)
                    throw new IllegalArgumentException("NASM failed: " + message);
                return reader.read(output, listing, map);
            } finally {
                Files.deleteIfExists(map);
                Files.deleteIfExists(output);
                Files.deleteIfExists(listing);
                Files.deleteIfExists(asm);
                Files.deleteIfExists(dir);
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public static long payload(final Path path, final AsmNasmFormat format) throws IOException {
        return format == AsmNasmFormat.BIN ? Files.size(path) : coff(path).bytes();
    }

    /** Measure and model exactly the same COFF object, excluding headers, symbols and BSS. */
    record Modeled(Payload payload, double bits) {}

    static Modeled modeled(final AsmProgramNode program, final AsmNasmFormat format) {
        if (format == AsmNasmFormat.BIN) throw new IllegalArgumentException("Expected COFF");
        return assemble(AsmNasmWriterVisitor.generate(program, format), format, (path, listing, map) -> {
            final var bytes = new ByteArrayOutputStream();
            final var payload = coff(path, bytes);
            return new Modeled(payload, AsmCompressionModel.bits(bytes.toByteArray()));
        });
    }

    public static Payload coff(final Path path) throws IOException {
        return coff(path, null);
    }

    /** Initialized sections in object order, without headers, symbols or relocations. */
    public static byte[] initializedBytes(final Path path, final AsmNasmFormat format) throws IOException {
        if (format == AsmNasmFormat.BIN) return Files.readAllBytes(path);
        final var bytes = new ByteArrayOutputStream();
        coff(path, bytes);
        return bytes.toByteArray();
    }

    private static Payload coff(final Path path, final ByteArrayOutputStream bytes) throws IOException {
        final var object = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
        long code = 0;
        long data = 0;
        for (int i = 0; i < Short.toUnsignedInt(object.getShort(2)); i++) {
            final int header = 20 + i * 40;
            final int offset = object.getInt(header + 20);
            if (offset == 0) continue;
            if (bytes != null) bytes.write(object.array(), offset, object.getInt(header + 16));
            final long size = Integer.toUnsignedLong(object.getInt(header + 16));
            if ((object.getInt(header + 36) & 0x20) != 0) code += size;
            else data += size;
        }
        return new Payload(code, data, 0);
    }
}

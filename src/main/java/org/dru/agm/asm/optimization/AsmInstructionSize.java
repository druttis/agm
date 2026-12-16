package org.dru.agm.asm.optimization;

import org.dru.agm.asm.analysis.AsmControlFlow;
import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;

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
        try {
            final var dir = Files.createTempDirectory("agm-size-");
            final var asm = dir.resolve("code.asm");
            final var listing = dir.resolve("code.lst");
            final var output = dir.resolve("code.obj");
            try {
                Files.writeString(asm, source);
                final var process = new ProcessBuilder(System.getenv().getOrDefault("NASM_EXE", "nasm"),
                        "-Werror", "-f", format.format(), "-l", listing.toString(), "-o", output.toString(),
                        asm.toString()).redirectErrorStream(true).start();
                final var message = new String(process.getInputStream().readAllBytes());
                if (process.waitFor() != 0)
                    throw new IllegalArgumentException("NASM failed: " + message);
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
            } finally {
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

    private static long payload(final Path path, final AsmNasmFormat format) throws IOException {
        if (format == AsmNasmFormat.BIN)
            return Files.size(path);
        final var object = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN);
        long total = 0;
        for (int i = 0; i < Short.toUnsignedInt(object.getShort(2)); i++) {
            final int header = 20 + i * 40;
            if (object.getInt(header + 20) != 0)
                total += Integer.toUnsignedLong(object.getInt(header + 16));
        }
        return total;
    }
}

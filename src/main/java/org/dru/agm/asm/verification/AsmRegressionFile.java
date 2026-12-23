package org.dru.agm.asm.verification;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.instruction.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static java.util.stream.Collectors.joining;

/** Versioned UTF-8 properties. AST operands are typed tokens, independent of NASM syntax. */
final class AsmRegressionFile {
    private final Properties data = new Properties();

    private String get(final String key) {
        final var value = data.getProperty(key);
        if (value == null)
            throw new IllegalArgumentException("Missing " + key);
        return value;
    }

    private static String cell(final AsmMemoryImage.Cell cell) {
        return cell.value() + "," + (cell.readable() ? 1 : 0) + "," + (cell.writable() ? 1 : 0);
    }

    private static AsmMemoryImage.Cell cell(final String value) {
        final var fields = value.split(",");
        if (fields.length != 3 || !fields[1].matches("[01]") || !fields[2].matches("[01]"))
            throw new IllegalArgumentException("Invalid cell");
        return new AsmMemoryImage.Cell(Byte.parseByte(fields[0]), fields[1].equals("1"), fields[2].equals("1"));
    }

    private static String operand(final AsmOperand arg, final List<AsmSymbol> symbols) {
        return switch (arg) {
            case AsmImmediate k -> "i," + k.value();
            case AsmRegister r -> "r," + r.name();
            case AsmSymbolReference ref -> "s," + symbols.indexOf(ref.symbol());
            case AsmMemory m -> "m," + m.size() + "," + m.addressSize() + "," + m.base() + ","
                    + m.index() + "," + m.scale() + "," + m.displacement();
            default -> throw new IllegalArgumentException("Unsupported operand");
        };
    }

    private static AsmOperand operand(final String token, final List<AsmSymbol> symbols) {
        final var f = token.split(",");
        return switch (f[0]) {
            case "i" -> new AsmImmediate(Long.parseLong(f[1]));
            case "r" -> AsmRegister.valueOf(f[1]);
            case "s" -> new AsmSymbolReference(symbols.get(Integer.parseInt(f[1])));
            case "m" -> new AsmMemory(AsmOperandSize.valueOf(f[1]),
                    f[2].equals("null") ? null : AsmAddressSize.valueOf(f[2]),
                    f[3].equals("null") ? null : AsmRegister.valueOf(f[3]),
                    f[4].equals("null") ? null : AsmRegister.valueOf(f[4]),
                    Integer.parseInt(f[5]), Long.parseLong(f[6]), null);
            default -> throw new IllegalArgumentException("Invalid operand");
        };
    }

    private void writeProgram(final String key, final AsmProgramNode p) {
        final var symbols = List.copyOf(p.symbols().symbols().values());
        for (int i = 0; i < symbols.size(); i++) {
            final var symbol = symbols.get(i);
            data.setProperty(key + ".symbol." + i, symbol.kind() + " " + symbol.name());
        }
        final var nodes = p.sections().getFirst().children();
        data.setProperty(key + ".count", Integer.toString(nodes.size()));
        for (int i = 0; i < nodes.size(); i++) {
            final var node = nodes.get(i);
            final var row = new StringJoiner(" ");
            if (node instanceof AsmLabelNode label) {
                row.add("label").add(Integer.toString(symbols.indexOf(label.symbol())));
            } else {
                final var n = (AsmInstructionNode) node;
                row.add(n.opcode().name());
                n.operands().forEach(a -> row.add(operand(a, symbols)));
            }
            data.setProperty(key + "." + i, row.toString());
        }
    }

    private AsmProgramNode readProgram(final String key, final AsmTarget target) {
        final var symbols = new ArrayList<AsmSymbol>();
        while (data.containsKey(key + ".symbol." + symbols.size())) {
            final var parts = get(key + ".symbol." + symbols.size()).split(" ", 2);
            symbols.add(new AsmSymbol(parts[1], AsmBinding.LOCAL, AsmSymbolKind.valueOf(parts[0])));
        }
        final var nodes = new ArrayList<AsmNode>();
        final int count = Integer.parseInt(get(key + ".count"));
        if (count < 0 || count > data.size())
            throw new IllegalArgumentException("Invalid node count");
        for (int i = 0; i < count; i++) {
            final var parts = get(key + "." + i).split(" ");
            if (parts[0].equals("label"))
                nodes.add(new AsmLabelNode(symbols.get(Integer.parseInt(parts[1]))));
            else
                nodes.add(new AsmInstructionNode(AsmOpcode.valueOf(parts[0]),
                        Arrays.stream(parts).skip(1).map(a -> operand(a, symbols)).toList()));
        }
        return new AsmProgramNode(target, new AsmSymbolTable(symbols, List.of()),
                List.of(new AsmSectionNode(AsmSection.TEXT, nodes)));
    }

    static void save(final AsmRegression test, final Path path) throws IOException {
        final var file = new AsmRegressionFile();
        final var p = file.data;
        final var target = test.original().target();
        final var input = test.input();
        p.setProperty("version", test.observations().isPresent() ? "2" : "1");
        test.observations().ifPresent(o -> {
            p.setProperty("observe.registers", o.registers().stream().sorted().map(Enum::name).collect(joining(",")));
            p.setProperty("observe.flags", o.flags().stream().sorted().map(Enum::name).collect(joining(",")));
            p.setProperty("observe.memory", o.memory().stream().map(r -> r.start() + ":" + r.length()).collect(joining(",")));
            p.setProperty("observe.exit", Boolean.toString(o.exit()));
            p.setProperty("observe.fault", Boolean.toString(o.fault()));
        });
        p.setProperty("mode", target.mode().name());
        p.setProperty("features", target.features().stream().map(Enum::name).sorted().collect(joining(",")));
        p.setProperty("pass", test.pass());
        p.setProperty("seed", Long.toString(test.seed()));
        p.setProperty("steps", Integer.toString(test.limits().steps()));
        p.setProperty("paths", Integer.toString(test.limits().paths()));
        p.setProperty("registers", input.registers().stream().map(String::valueOf).collect(joining(",")));
        input.flags().forEach((flag, set) -> p.setProperty("flag." + flag, set.toString()));
        final var memory = input.memory();
        p.setProperty("fallback", cell(memory.fallback()));
        if (memory.seed() != null)
            p.setProperty("memorySeed", memory.seed().toString());
        memory.cells().forEach((address, value) -> p.setProperty("byte." + address, cell(value)));
        file.writeProgram("original", test.original());
        file.writeProgram("candidate", test.candidate());
        try (final var out = Files.newBufferedWriter(path, StandardOpenOption.CREATE_NEW)) {
            p.store(out, "AGM regression");
        }
    }

    static AsmRegression load(final Path path) throws IOException {
        final var file = new AsmRegressionFile();
        try (final var in = Files.newBufferedReader(path)) {
            file.data.load(in);
            return file.read();
        } catch (final IllegalArgumentException | IndexOutOfBoundsException invalid) {
            throw new IOException("Invalid AGM regression " + path, invalid);
        }
    }

    private boolean option(final String key) {
        return switch (get(key)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Invalid " + key);
        };
    }

    private AsmObservations observations() {
        final var registers = EnumSet.noneOf(AsmRegister.class);
        final var flags = EnumSet.noneOf(AsmEffects.Flag.class);
        final var ranges = new ArrayList<AsmObservations.Range>();
        if (!get("observe.registers").isEmpty())
            for (final var name : get("observe.registers").split(",", -1)) registers.add(AsmRegister.valueOf(name));
        if (!get("observe.flags").isEmpty())
            for (final var name : get("observe.flags").split(",", -1)) flags.add(AsmEffects.Flag.valueOf(name));
        if (!get("observe.memory").isEmpty())
            for (final var range : get("observe.memory").split(",", -1)) {
                final var pair = range.split(":", -1);
                if (pair.length != 2) throw new IllegalArgumentException("Invalid memory range");
                ranges.add(new AsmObservations.Range(Long.parseLong(pair[0]), Long.parseLong(pair[1])));
            }
        return new AsmObservations(registers, flags, ranges, option("observe.exit"), option("observe.fault"));
    }

    private AsmRegression read() {
        final Optional<AsmObservations> observations = switch (get("version")) {
            case "1" -> Optional.empty();
            case "2" -> Optional.of(observations());
            default -> throw new IllegalArgumentException("Unsupported version");
        };
        final var features = EnumSet.noneOf(AsmFeature.class);
        if (!get("features").isEmpty())
            for (final var name : get("features").split(","))
                features.add(AsmFeature.valueOf(name));
        final var target = new AsmTarget(AsmMode.valueOf(get("mode")), features);
        final var registers = Arrays.stream(get("registers").split(",")).map(Long::valueOf).toList();
        final var flags = new EnumMap<AsmEffects.Flag, Boolean>(AsmEffects.Flag.class);
        final var cells = new HashMap<Long, AsmMemoryImage.Cell>();
        for (final var key : data.stringPropertyNames()) {
            if (key.startsWith("flag.")) {
                if (!Set.of("true", "false").contains(get(key)))
                    throw new IllegalArgumentException("Invalid flag");
                flags.put(AsmEffects.Flag.valueOf(key.substring(5)), Boolean.valueOf(get(key)));
            } else if (key.startsWith("byte.")) {
                cells.put(Long.valueOf(key.substring(5)), cell(get(key)));
            }
        }
        final var memory = new AsmMemoryImage(cell(get("fallback")), cells,
                data.containsKey("memorySeed") ? Long.valueOf(get("memorySeed")) : null);
        return new AsmRegression(get("pass"), Long.parseLong(get("seed")),
                new AsmFlow.Limits(Integer.parseInt(get("steps")), Integer.parseInt(get("paths"))),
                new AsmEmulator.State(registers, flags, memory, null),
                readProgram("original", target), readProgram("candidate", target), observations);
    }
}

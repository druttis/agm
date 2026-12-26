package org.dru.agm.asm.instruction;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.codegen.nasm.*;
import org.dru.agm.asm.module.AsmSection;
import org.dru.agm.asm.module.AsmSymbolTable;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.source.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmFormTest {
    private static final AsmSymbolReference DEST = new AsmSymbolReference(new AsmSymbol("dest", AsmBinding.LOCAL));

    private static AsmOperand sample(final AsmOperandSpec spec, final AsmMode mode) {
        return switch (spec.kind()) {
            case GPR_REG -> switch (spec.size()) {
                case BYTE -> AL;
                case WORD -> AX;
                case DWORD -> EAX;
                case QWORD -> RAX;
                default -> throw new AssertionError(spec);
            };
            case MEM, ADDRESS -> new AsmMemory(spec.size() == null ? AsmOperandSize.DWORD : spec.size(),
                    switch (mode) {
                        case BITS16 -> BX;
                        case BITS32 -> EBX;
                        case BITS64 -> RBX;
                    }, 0);
            case COUNT -> CL;
            case IMM, SIGNED_IMM -> new AsmImmediate(4);
            case SYMBOL -> DEST;
            case ST -> ST1;
            case TOP -> ST0;
            case MM -> MM1;
            case VECTOR -> XMM1;
            case WIDE -> YMM1;
            case SEG, SEG_DEST -> DS;
            case ACC8 -> AL;
            case ACC16 -> AX;
            case PORT -> DX;
        };
    }

    private static AsmInstructionNode sample(final AsmForm form, final AsmMode mode) {
        return new AsmInstructionNode(form.opcode(), form.operands().stream().map(s -> sample(s, mode)).toList());
    }

    @Test
    void everyFormResolvesInItsDeclaredModes() {
        int count = 0;
        for (final var op : AsmOpcode.values()) {
            assertFalse(AsmInstructions.forms(op).isEmpty(), op.name());
            for (final var form : AsmInstructions.forms(op)) {
                count++;
                for (final var mode : AsmMode.values()) {
                    final var node = sample(form, mode);
                    final var target = new AsmTarget(mode, form.requiredFeatures());
                    assertEquals(form.modes().contains(mode), form.matches(node, target), form::toString);
                    if (form.modes().contains(mode)) {
                        assertSame(form, AsmInstructions.resolve(node, target));
                        final var effects = AsmEffects.analyze(node, target);
                        assertTrue(Collections.disjoint(effects.flagsWritten(), effects.flagsUndefined()));
                        final var missing = new ArrayList<>(node.operands());
                        if (missing.isEmpty())
                            missing.add(EAX);
                        else
                            missing.removeLast();
                        assertFalse(form.matches(node.withOperands(missing), target));
                        if (form.feature() != null)
                            assertFalse(form.matches(node, new AsmTarget(mode, Set.of())));
                    }
                }
            }
        }
        System.out.println(AsmOpcode.values().length + " opcodes, " + count + " forms");
    }

    @Tag("native")
    @Test
    void assembleAllForms(@TempDir final Path directory) throws Exception {
        for (final var mode : AsmMode.values()) {
            final var nodes = new ArrayList<AsmNode>();
            nodes.add(new AsmLabelNode(DEST.symbol()));
            for (final var op : AsmOpcode.values())
                for (final var form : AsmInstructions.forms(op))
                    if (form.modes().contains(mode))
                        nodes.add(op.countedLoop() ? 1 : nodes.size(), sample(form, mode));
            final var program = new AsmProgramNode(new AsmTarget(mode, Set.of(AsmFeature.values())),
                    new AsmSymbolTable(List.of(DEST.symbol()), List.of()),
                    List.of(new AsmSectionNode(AsmSection.TEXT, nodes)));
            final var source = AsmNasmWriterVisitor.generate(program, AsmNasmFormat.BIN);
            final var subset = nodes.stream().filter(n -> {
                if (!(n instanceof AsmInstructionNode instruction)) return true;
                final var op = instruction.opcode();
                return op.setCondition() || op.conditionalMove() || AsmStringOperation.of(op) != null
                        || AsmInstructions.resolve(instruction, program.target()).feature() == AsmFeature.X87
                        || op == AsmOpcode.SHLD || op == AsmOpcode.SHRD || op == AsmOpcode.RCL || op == AsmOpcode.RCR
                        || instruction.operands().size() == 2 && instruction.operands().getLast() instanceof AsmSymbolReference;
            }).toList();
            final var roundTrip = program.withSections(List.of(new AsmSectionNode(AsmSection.TEXT, subset)));
            final var text = AsmNasmWriterVisitor.generate(roundTrip, AsmNasmFormat.BIN);
            final var file = AsmSourceFile.parse(directory.resolve("roundtrip.asm"), text);
            final var parsed = AsmNasmParser.parse(AsmPreprocessorVisitor.preprocess(file), program.target());
            assertEquals(text, AsmNasmWriterVisitor.generate(parsed.program(), AsmNasmFormat.BIN));
            final var lines = source.lines().toList();
            Files.writeString(directory.resolve("forms.asm"), source);
            final var process = new ProcessBuilder(System.getenv().getOrDefault("NASM_EXE", "nasm.exe"),
                    "-Werror", "-f", "bin", "forms.asm", "-o", "forms.bin")
                    .directory(directory.toFile()).redirectErrorStream(true).start();
            final var log = process.inputReader().readAllLines();
            assertEquals(0, process.waitFor(), () -> mode + " " + log.stream().map(line -> {
                final var parts = line.split(":");
                return line + (parts.length > 2 && parts[1].matches("[0-9]+")
                        ? " " + lines.get(Integer.parseInt(parts[1]) - 1) : "");
            }).toList());
            System.out.println(mode + " assembled " + (nodes.size() - 1) + " forms");
        }
    }
}

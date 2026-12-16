package org.dru.agm.asm.codegen.nasm;

import org.dru.agm.asm.ast.*;
import org.dru.agm.asm.module.*;
import org.dru.agm.asm.operand.*;
import org.dru.agm.asm.x86.*;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.dru.agm.asm.codegen.nasm.AsmNasmFormat.*;
import static org.dru.agm.asm.instruction.AsmOpcode.*;
import static org.dru.agm.asm.module.AsmBinding.*;
import static org.dru.agm.asm.module.AsmSection.*;
import static org.dru.agm.asm.x86.AsmMode.*;
import static org.dru.agm.asm.x86.AsmOperandSize.*;
import static org.dru.agm.asm.x86.AsmRegister.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmNasmWriterTest {
    @TempDir Path temp;

    private static AsmProgramNode simple(final AsmMode mode, final AsmSection section, final AsmNode... nodes) {
        return new AsmProgramNode(new AsmTarget(mode, Set.of()), new AsmSymbolTable(List.of(), List.of()),
                List.of(new AsmSectionNode(section, List.of(nodes))));
    }

    private static AsmProgramNode module(final AsmMode mode) {
        final var main = new AsmSymbol("start", GLOBAL, AsmSymbolKind.FUNCTION);
        final var ext = new AsmSymbol("helper", EXTERN, AsmSymbolKind.FUNCTION);
        final var done = new AsmSymbol(".done", LOCAL);
        final var value = new AsmSymbol("eax", LOCAL, AsmSymbolKind.DATA);
        final var symbols = new AsmSymbolTable(List.of(main, ext, done, value),
                List.of(new AsmExport(main, "public_api")));
        final var memory = new AsmMemory(DWORD, null, mode == BITS64 ? RIP : null, null, 1, 0, value);
        final var fn = new AsmFunctionNode(main, new AsmBlockNode(List.of(
                new AsmInstructionNode(CALL, new AsmSymbolReference(ext)),
                new AsmInstructionNode(MOV, EAX, memory),
                new AsmInstructionNode(TEST, EAX, EAX),
                new AsmInstructionNode(JZ, new AsmSymbolReference(done)),
                new AsmInstructionNode(INC, EAX),
                new AsmLabelNode(done), new AsmInstructionNode(RET))));
        return new AsmProgramNode(new AsmTarget(mode, Set.of()), symbols, List.of(
                new AsmSectionNode(TEXT, List.of(fn)),
                new AsmSectionNode(RDATA, List.of(new AsmLabelNode(value),
                        new AsmDataNode(DWORD, new byte[]{1, 2, 3, 4}))),
                new AsmSectionNode(new AsmSection(".custom", DATA.flags()), List.of(
                        new AsmDataNode(BYTE, new byte[]{7}), new AsmAlignNode(4),
                        new AsmDataNode(WORD, new byte[]{5, 6}))),
                new AsmSectionNode(BSS, List.of(new AsmReserveNode(BYTE, 1),
                        new AsmAlignNode(8), new AsmReserveNode(DWORD, 2)))));
    }

    @Test
    void exportsStaySeparateAndOutputIsDeterministic() {
        final var program = module(BITS64);
        final var source = AsmNasmWriterVisitor.generate(program, WIN64);
        assertEquals(source, AsmNasmWriterVisitor.generate(program, WIN64));
        assertTrue(source.startsWith("bits 64\nglobal $start\nextern $helper\n"));
        assertTrue(source.contains("mov eax, dword [rel $eax]"));
        assertTrue(source.contains("dd 0x04030201"));
        assertFalse(source.contains("public_api"));
        assertFalse(source.contains("global $eax"));
    }

    @Test
    void rejectsUnsupportedFormatsNamesAndUnvalidatedInput() {
        assertThrows(IllegalArgumentException.class, () -> AsmNasmWriterVisitor.generate(module(BITS64), WIN32));
        assertThrows(IllegalArgumentException.class, () -> AsmNasmWriterVisitor.generate(module(BITS32), BIN));
        final var invalid = simple(BITS16, TEXT, new AsmInstructionNode(INC, RAX));
        assertThrows(IllegalArgumentException.class, () -> AsmNasmWriterVisitor.generate(invalid, BIN));
        final var section = new AsmSection(".text\nbits 64", TEXT.flags());
        assertThrows(IllegalArgumentException.class, () -> AsmNasmWriterVisitor.generate(simple(BITS32, section), WIN32));
        final var symbol = new AsmSymbol("bad\nret", LOCAL);
        final var program = new AsmProgramNode(new AsmTarget(BITS32, Set.of()),
                new AsmSymbolTable(List.of(symbol), List.of()),
                List.of(new AsmSectionNode(TEXT, List.of(new AsmLabelNode(symbol)))));
        assertThrows(IllegalArgumentException.class, () -> AsmNasmWriterVisitor.generate(program, WIN32));
    }

    private byte[] assemble(final AsmProgramNode program, final AsmNasmFormat format) throws Exception {
        final var source = AsmNasmWriterVisitor.generate(program, format);
        Files.writeString(temp.resolve("program.asm"), source);
        final var process = new ProcessBuilder(System.getenv().getOrDefault("NASM_EXE", "nasm.exe"),
                "-f", format.format(), "-Werror", "program.asm", "-o", "program.obj")
                .directory(temp.toFile()).redirectErrorStream(true).start();
        final var log = process.inputReader().readAllLines();
        assertEquals(0, process.waitFor(), () -> source + log);
        return Files.readAllBytes(temp.resolve("program.obj"));
    }

    @Test
    @Tag("native")
    void win32AndWin64Objects() throws Exception {
        for (final var mode : List.of(BITS32, BITS64)) {
            final var bytes = assemble(module(mode), mode == BITS32 ? WIN32 : WIN64);
            final var coff = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(mode == BITS32 ? 0x14c : 0x8664, Short.toUnsignedInt(coff.getShort(0)));
            assertEquals(4, coff.getShort(2));
            final var sections = new HashMap<String, Integer>();
            for (int i = 0; i < 4; i++) {
                final int header = 20 + i * 40;
                sections.put(new String(bytes, header, 8, StandardCharsets.US_ASCII).trim(), header);
            }
            final int code = sections.get(".text");
            assertEquals(2, coff.getShort(code + 32));
            assertEquals(0x60000000, coff.getInt(code + 36) & 0xe0000000);
            final int ro = sections.get(".rdata");
            assertEquals(0x40000000, coff.getInt(ro + 36) & 0xe0000000);
            assertEquals(0x04030201, coff.getInt(coff.getInt(ro + 20)));
            final int custom = sections.get(".custom");
            assertEquals(0xc0000000, coff.getInt(custom + 36) & 0xe0000000);
            final int data = coff.getInt(custom + 20);
            assertArrayEquals(new byte[]{7, 0, 0, 0, 5, 6}, Arrays.copyOfRange(bytes, data, data + 6));
            final int bss = sections.get(".bss");
            assertEquals(16, coff.getInt(bss + 16));
            assertEquals(0, coff.getInt(bss + 20));
            final var external = new HashMap<String, Short>();
            for (int i = 0; i < coff.getInt(12); i++) {
                final int p = coff.getInt(8) + i * 18;
                if (bytes[p + 16] == 2)
                    external.put(new String(bytes, p, 8, StandardCharsets.US_ASCII).trim(), coff.getShort(p + 12));
                i += Byte.toUnsignedInt(bytes[p + 17]);
            }
            assertEquals(Map.of("start", (short) 1, "helper", (short) 0), external);
        }
    }

    @Test
    @Tag("native")
    void flat16PreservesAddressesAndWideData() throws Exception {
        final var wide = new byte[16];
        Arrays.fill(wide, (byte) 0xff);
        final var program = simple(BITS16, TEXT,
                new AsmInstructionNode(MOV, AX, new AsmMemory(WORD, BX, SI, 1, 4)),
                new AsmInstructionNode(MOV, AX, new AsmMemory(WORD, EDX, ECX, 4, -8)),
                new AsmInstructionNode(RET), new AsmDataNode(TWORD, Arrays.copyOf(wide, 10)),
                new AsmDataNode(OWORD, wide), new AsmDataNode(QWORD, Arrays.copyOf(wide, 8)));
        final var bytes = assemble(program, BIN);
        final var expected = HexFormat.of().parseHex("8b4004678b448af8c3" + "ff".repeat(34));
        assertArrayEquals(expected, bytes);
    }

    @Test
    @Tag("native")
    void relativeDisplacementUsesEndOfInstruction() throws Exception {
        final var program = simple(BITS64, TEXT,
                new AsmInstructionNode(MOV, EAX, new AsmMemory(DWORD, RIP, -4)),
                new AsmInstructionNode(MOV, EAX, new AsmMemory(DWORD, RIP, 8)));
        assertArrayEquals(HexFormat.of().parseHex("8b05fcffffff8b0508000000"), assemble(program, BIN));
    }
}

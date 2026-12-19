package org.dru.agm.asm.source;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.*;
import static org.dru.agm.asm.source.AsmSourceToken.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class AsmSourceFileTest {
    private static final Path FILE = Path.of("src", "test.asm");
    private static final String MIXED = "\t; räksmörgås\r\n\r\n%define A 0x12 \\\n  + 1 ; kommentar\r"
            + "%if 0\n\t%unknown \"a;b\"\r\n%else\n db 'ö'\t \r%endif";

    @Test
    void unicodeAndLegacyEncodingsRoundTrip(@TempDir final Path dir) throws Exception {
        final var encodings = Map.of("efbbbf", UTF_8, "fffe", UTF_16LE, "feff", UTF_16BE,
                "fffe0000", UTF_32LE, "0000feff", UTF_32BE, "", UTF_8);
        for (final var entry : encodings.entrySet()) {
            final var bom = HexFormat.of().parseHex(entry.getKey());
            final var content = MIXED.getBytes(entry.getValue());
            final var bytes = Arrays.copyOf(bom, bom.length + content.length);
            System.arraycopy(content, 0, bytes, bom.length, content.length);
            final var path = Files.write(dir.resolve("input.asm"), bytes);
            final var source = AsmSourceFile.read(path);
            assertEquals(path, source.path());
            assertEquals(entry.getValue(), source.charset());
            assertEquals(bom.length != 0, source.hasBom());
            assertEquals(MIXED, source.render());
            assertEquals(MIXED, source.text());
            assertEquals(0, source.tokens().getFirst().span().start());
            final var copy = dir.resolve("copy.asm");
            source.write(copy);
            assertEquals(-1, Files.mismatch(path, copy));
        }
        final var ansi = Charset.forName("windows-1252");
        final var legacy = Files.write(dir.resolve("legacy.asm"), MIXED.getBytes(ansi));
        assertThrows(CharacterCodingException.class, () -> AsmSourceFile.read(legacy));
        final var source = AsmSourceFile.read(legacy, ansi);
        assertEquals(ansi, source.charset());
        assertEquals(MIXED, source.render());
        assertArrayEquals(Files.readAllBytes(legacy), source.bytes());
    }

    @Test
    void emptyFilesAndNonCanonicalEncoding(@TempDir final Path dir) throws Exception {
        for (final var hex : List.of("", "efbbbf", "fffe", "feff", "fffe0000", "0000feff")) {
            final var bytes = HexFormat.of().parseHex(hex);
            final var source = AsmSourceFile.read(Files.write(dir.resolve("empty.asm"), bytes));
            assertTrue(source.nodes().isEmpty());
            assertEquals("", source.render());
            assertArrayEquals(bytes, source.bytes());
        }
        // The generic UTF-16 encoder would add a BOM to this big-endian input.
        final var plain = MIXED.getBytes(UTF_16BE);
        final var source = AsmSourceFile.read(Files.write(dir.resolve("plain.asm"), plain), UTF_16);
        assertFalse(source.hasBom());
        assertEquals(MIXED, source.render());
        assertArrayEquals(plain, source.bytes());
    }

    @Test
    void everyPhysicalCharacterBelongsToOneToken() throws Exception {
        final var text = MIXED + "\r\n; 🦊\n\tmov eax, [ebx+4]\n";
        final var source = AsmSourceFile.parse(FILE, text);
        int start = 0;
        int line = 1;
        int column = 1;
        for (final var token : source.tokens()) {
            final var span = token.span();
            assertEquals(new AsmSourceSpan(FILE, line, column, start, start + token.text().length()), span);
            assertEquals(token.text(), text.substring(span.start(), span.end()));
            for (int i = start; i < span.end(); i++) {
                if (text.charAt(i) == '\n' || text.charAt(i) == '\r') {
                    if (text.charAt(i) == '\r' && text.startsWith("\r\n", i))
                        i++;
                    line++;
                    column = 1;
                } else {
                    column++;
                }
            }
            start = span.end();
        }
        assertEquals(text.length(), start);
        assertEquals(text, source.render());
        assertArrayEquals(text.getBytes(UTF_8), source.bytes());
        assertTrue(source.tokens().stream().anyMatch(t -> t.kind() == CONTINUATION));
    }

    @Test
    void numbersOperatorsStringsAndMacroTokens() {
        final var text = "db 0xff, 0h12, 0FFh, 42d, 0t20, 0o77, 12q, 101y, 0b1_0, $0ff, 1.2e-3, 0x1.fp+2\n"
                + "db 'a;b', \"x,y\", `a\\`;b` ; rest\n"
                + "%if (a << 2) >= 1 && b >>> 1 != 0 || !c\n"
                + "%%loop: mov $eax, %1 %+ %{2}\n%endif";
        final var source = AsmSourceFile.parse(FILE, text);
        assertEquals(List.of("0xff", "0h12", "0FFh", "42d", "0t20", "0o77", "12q", "101y", "0b1_0",
                "$0ff", "1.2e-3", "0x1.fp+2", "2", "1", "1", "0"), values(source, NUMBER));
        assertEquals(List.of("'a;b'", "\"x,y\"", "`a\\`;b`"), values(source, STRING));
        assertEquals(List.of("; rest"), values(source, COMMENT));
        assertEquals(List.of("<<", ">=", "&&", ">>>", "!=", "||", "!", "%+"), values(source, OPERATOR));
        assertEquals(List.of("%1", "%{2}"), values(source, PARAMETER));
        assertTrue(values(source, IDENTIFIER).containsAll(List.of("%%loop", "$eax")));
        assertEquals(text, source.render());
    }

    private static List<String> values(final AsmSourceFile file, final AsmSourceToken.Kind kind) {
        return file.tokens().stream().filter(t -> t.kind() == kind).map(AsmSourceToken::value).toList();
    }

    @Test
    void spliceBeforeRecognizingCommentsStringsAndDirectives() {
        final var text = "%def\\\rine fo\\\no \"a\\\r\n;b\" ; comment\\\n%endif\n\t%undef foo";
        final var source = AsmSourceFile.parse(FILE, text);
        assertEquals(2, source.nodes().size());
        final var def = assertInstanceOf(AsmDefineNode.class, source.nodes().getFirst());
        assertEquals("foo", def.name());
        assertEquals("\"a;b\"", def.replacement().getFirst().value());
        assertEquals("\"a\\\r\n;b\"", def.replacement().getFirst().text());
        assertEquals(List.of("; comment%endif"), values(source, COMMENT));
        final var end = assertInstanceOf(AsmUndefNode.class, source.nodes().getLast());
        assertEquals(6, end.span().line());
        assertEquals(2, end.line().content().getFirst().span().column());
        assertEquals(text, source.render());
    }

    @Test
    void emptyUnknownAndIncompleteInputRemainsLossless() throws Exception {
        for (final var text : List.of("", "\n", " \t", "\\\n", "%unknown arg ; comment", "%endmacro\n",
                "%if 1\r\n%define X 0\n%else\n%macro f 2\n%rep 3\n%bad", "db 'unfinished", "\n\r\n\r")) {
            final var source = AsmSourceFile.parse(FILE, text);
            assertEquals(text, source.render());
            assertArrayEquals(text.getBytes(UTF_8), source.bytes());
        }
        final var source = AsmSourceFile.parse(FILE, "%weird 12\n; %if 0\n\n");
        assertEquals(3, source.nodes().size());
        assertTrue(source.nodes().stream().allMatch(AsmRawLineNode.class::isInstance));
    }

    @Test
    void seededFragmentsPreserveTheirExactSpelling() {
        final var random = new Random(23);
        final var pieces = List.of("\n", "\r", "\r\n", "a", ";", " ", "\t", "`", "'", "\"", "\\", "\\\n",
                "%", "%{", "}", "%if", "%else", "%endif", "%macro", "%rep", "%%x:", "0x1", ">>", "å");
        for (int test = 0; test < 200; test++) {
            final var text = new StringBuilder();
            for (int i = 0; i < 80; i++)
                text.append(pieces.get(random.nextInt(pieces.size())));
            assertEquals(text.toString(), AsmSourceFile.parse(FILE, text.toString()).render(), "case " + test);
        }
    }
}

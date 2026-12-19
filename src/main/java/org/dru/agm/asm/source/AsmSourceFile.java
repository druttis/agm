package org.dru.agm.asm.source;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.*;

/** Immutable NASM source. Offsets refer to decoded text without the encoding marker. */
public final class AsmSourceFile {
    private enum Marker {
        UTF32LE("fffe0000", UTF_32LE), UTF32BE("0000feff", UTF_32BE),
        UTF8("efbbbf", UTF_8), UTF16LE("fffe", UTF_16LE), UTF16BE("feff", UTF_16BE);

        private final byte[] bytes;
        private final Charset charset;

        Marker(final String hex, final Charset charset) {
            bytes = HexFormat.of().parseHex(hex);
            this.charset = charset;
        }

        private boolean matches(final byte[] input) {
            return input.length >= bytes.length && Arrays.equals(bytes, 0, bytes.length, input, 0, bytes.length);
        }
    }

    private final Path path;
    private final Charset charset;
    private final byte[] bom;
    private final String text;
    private final byte[] nonCanonicalBytes;
    private final List<AsmSourceNode> nodes;

    private AsmSourceFile(final Path path, final Charset charset, final byte[] bom,
                          final String text, final byte[] nonCanonicalBytes) {
        this.path = Objects.requireNonNull(path);
        this.charset = charset;
        this.bom = bom;
        this.text = text;
        this.nonCanonicalBytes = nonCanonicalBytes;
        final var lines = new AsmSourceLexer(path, text).scan();
        nodes = new AsmSourceParser().parse(lines);
    }

    public static AsmSourceFile read(final Path path) throws IOException {
        return read(path, UTF_8);
    }

    /** The fallback is used only when there is no Unicode BOM. Decoding is strict. */
    public static AsmSourceFile read(final Path path, final Charset fallback) throws IOException {
        return decode(path, Files.readAllBytes(path), fallback);
    }

    static AsmSourceFile decode(final Path path, final byte[] input, final Charset fallback) throws IOException {
        var encoding = Objects.requireNonNull(fallback);
        byte[] prefix = new byte[0];
        for (final var marker : Marker.values()) {
            if (marker.matches(input)) {
                encoding = marker.charset;
                prefix = marker.bytes;
                break;
            }
        }
        final var buffer = ByteBuffer.wrap(input, prefix.length, input.length - prefix.length);
        final var text = encoding.newDecoder().decode(buffer.duplicate()).toString();
        // Preserve the original spelling only if the charset cannot reproduce it.
        final boolean canonical = encoding.equals(UTF_8) || canReproduce(encoding, text, buffer);
        return new AsmSourceFile(path, encoding, prefix, text, canonical ? null : input.clone());
    }

    private static boolean canReproduce(final Charset encoding, final String text, final ByteBuffer input) {
        if (!encoding.canEncode())
            return false;
        try {
            return input.equals(encoding.newEncoder().encode(CharBuffer.wrap(text)));
        } catch (final CharacterCodingException unrepresentable) {
            return false;
        }
    }

    public static AsmSourceFile parse(final Path path, final String text) {
        return new AsmSourceFile(path, UTF_8, new byte[0], Objects.requireNonNull(text), null);
    }

    AsmSourceFile withText(final String replacement) {
        if (text.equals(replacement)) return this;
        if (nonCanonicalBytes != null || !charset.newEncoder().canEncode(replacement))
            throw new IllegalArgumentException("Cannot preserve original source encoding");
        return new AsmSourceFile(path, charset, bom, replacement, null);
    }

    public Path path() { return path; }
    public Charset charset() { return charset; }
    public boolean hasBom() { return bom.length != 0; }
    public String text() { return text; }
    public List<AsmSourceNode> nodes() { return nodes; }

    public <D> void accept(final AsmSourceVisitor<D> visitor, final D context) {
        visitor.visitAll(nodes, context);
    }

    public List<AsmSourceToken> tokens() {
        final var tokens = new ArrayList<AsmSourceToken>();
        accept((line, list) -> list.addAll(line.tokens()), tokens);
        return List.copyOf(tokens);
    }

    public String render() {
        final var output = new StringBuilder(text.length());
        accept((line, out) -> line.tokens().forEach(token -> out.append(token.text())), output);
        return output.toString();
    }

    public byte[] bytes() throws CharacterCodingException {
        final var rendered = render();
        if (nonCanonicalBytes != null && rendered.equals(text))
            return nonCanonicalBytes.clone();
        final var body = charset.newEncoder().encode(CharBuffer.wrap(rendered));
        final byte[] result = Arrays.copyOf(bom, bom.length + body.remaining());
        body.get(result, bom.length, body.remaining());
        return result;
    }

    public void write(final Path destination) throws IOException {
        Files.write(destination, bytes());
    }
}

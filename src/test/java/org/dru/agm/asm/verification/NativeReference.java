package org.dru.agm.asm.verification;

import java.io.IOException;
import java.lang.foreign.*;
import java.nio.file.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;

record NativeReference(Path temp) {
    static String linker() throws IOException {
        if (System.getenv("MSVC_LINK") != null)
            return System.getenv("MSVC_LINK");
        final var root = Path.of(System.getenv("ProgramFiles"), "Microsoft Visual Studio");
        if (Files.isDirectory(root)) {
            try (final var files = Files.find(root, 10, (p, a) -> p.endsWith("bin/Hostx64/x64/link.exe"))) {
                return files.map(Path::toString).max(String::compareTo).orElse("link.exe");
            }
        }
        return "link.exe";
    }

    private void run(final String... command) throws Exception {
        final var process = new ProcessBuilder(command).directory(temp.toFile()).redirectErrorStream(true).start();
        final var output = process.inputReader().readAllLines();
        assertEquals(0, process.waitFor(), output::toString);
    }

    SymbolLookup assemble(final Arena arena, final CharSequence code, final int samples) throws Exception {
        final var link = new ArrayList<>(List.of(linker(), "/nologo", "/dll", "/noentry", "/nodefaultlib",
                "/out:reference.dll", "reference.obj"));
        for (int i = 0; i < samples; i++)
            link.add("/export:sample" + i);
        Files.writeString(temp.resolve("reference.asm"), code);
        run(System.getenv().getOrDefault("NASM_EXE", "nasm.exe"), "-f", "win64", "-Werror",
                "reference.asm", "-o", "reference.obj");
        run(link.toArray(String[]::new));
        return SymbolLookup.libraryLookup(temp.resolve("reference.dll"), arena);
    }
}

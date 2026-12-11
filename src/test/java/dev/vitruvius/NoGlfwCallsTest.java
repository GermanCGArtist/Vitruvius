package dev.vitruvius;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Minecraft 26.3 runs on SDL: the GLFW classes are not in the game, so any call to a GLFW function throws
 * NoClassDefFoundError at run time (it crashed the workbench viewport's right mouse fly). Only GLFW's int constants
 * are safe, because javac copies them into our classes. Use LiskovUiHost (isKeyDown, isMouseDown, cursorX/Y,
 * captureCursor) instead.
 */
class NoGlfwCallsTest {
    private static final Pattern CALL = Pattern.compile("GLFW\\.glfw[A-Z]\\w*\\s*\\(");

    @Test
    void noGlfwFunctionCalls() throws IOException {
        List<String> hits = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                List<String> lines = Files.readAllLines(p);
                for (int i = 0; i < lines.size(); i++)
                    if (CALL.matcher(lines.get(i)).find()) hits.add(p + ":" + (i + 1) + "  " + lines.get(i).trim());
            }
        }
        assertTrue(hits.isEmpty(), "GLFW function calls crash on Minecraft 26.3 (SDL):\n" + String.join("\n", hits));
    }
}

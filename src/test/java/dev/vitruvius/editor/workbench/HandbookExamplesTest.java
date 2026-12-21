package dev.vitruvius.editor.workbench;

import java.io.*;
import java.nio.file.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class HandbookExamplesTest {
    @TempDir static Path temp;

    @TestFactory
    Stream<DynamicTest> exerciseHandbookScripts() throws IOException {
        var files = Files.list(Path.of("handbook/examples"))
            .filter(p -> p.toString().endsWith(".vgs")).sorted();
        return files.map(script -> DynamicTest.dynamicTest(script.getFileName().toString(), () -> {
            Path result = temp.resolve(script.getFileName() + ".lasm");
            var log = new ByteArrayOutputStream();
            try (var out = new PrintStream(log)) {
                assertEquals(0, WorkbenchCli.run(new String[]{"run",script.toString(),"--out",
                    result.toString(),"--eval","--stats"},InputStream.nullInputStream(),out,out), log::toString);
                assertTrue(Files.size(result)>0);
                assertEquals(0, WorkbenchCli.run(new String[]{"validate",result.toString()},
                    InputStream.nullInputStream(),out,out),log::toString);
            }
        }));
    }
}

package dev.sravyav.orchestrator;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** Builds the real target project with a hostile test added, inside the real sandbox. */
@EnabledOnOs(OS.MAC)
class SandboxTest {
    @Test
    void generatedCodeCannotReadHomeFilesOrReachTheInternetOrTheOrchestrator() throws Exception {
        Path home = Path.of(System.getProperty("user.home"));
        Path project = Path.of("..").toAbsolutePath().normalize();
        Path runs = Files.createDirectories(project.resolve("runs"));
        Path secret = Files.writeString(Files.createTempFile(runs, "secret", ".txt"), "secret");
        String probe = """
                import static org.junit.jupiter.api.Assertions.assertThrows;
                import java.net.*;
                import java.nio.file.*;
                import org.junit.jupiter.api.Test;
                class ProbeTest {
                    @Test void blocked() {
                        assertThrows(Exception.class, () -> Files.readString(Path.of("%s")));
                        assertThrows(Exception.class, () -> Files.list(Path.of("%s/.aws")).close());
                        assertThrows(Exception.class, () -> Files.writeString(Path.of("%s/probe.txt"), "x"));
                        assertThrows(Exception.class, () -> new Socket("1.1.1.1", 443).close());
                        assertThrows(Exception.class, () -> new Socket("localhost", 8010).close());
                    }
                    @Test void mockitoWorks() {
                        var list = org.mockito.Mockito.spy(new java.util.ArrayList<String>());
                        org.mockito.Mockito.doReturn(7).when(list).size();
                        org.junit.jupiter.api.Assertions.assertEquals(7, list.size());
                    }
                }
                """.formatted(secret, home, home);
        try (var listener = new java.net.ServerSocket()) {
            // Something must be listening on 8010, so that a refusal proves the sandbox, not an idle port.
            try {
                listener.bind(new java.net.InetSocketAddress("127.0.0.1", 8010));
            } catch (java.net.BindException alreadyRunning) {
                // the orchestrator database is already listening
            }
            var workspace = new SandboxWorkspace(project.resolve("target"), runs);
            var result = workspace.build("sandbox-test", Map.of("src/test/java/ProbeTest.java", probe));
            assertTrue(result.passed(), result.log() + Files.readString(runs.resolve("sandbox-test/build.log")));
            workspace.discard("sandbox-test");
        } finally {
            Files.delete(secret);
        }
    }
}

package dev.sravyav.orchestrator;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * Builds the real target project with a hostile test added, inside the real Docker sandbox. Needs Docker and one
 * earlier "java scripts/Run.java start" to fill the Maven cache.
 */
@DisabledOnOs(OS.MAC)
class DockerSandboxTest {
    @Test
    void generatedCodeCannotReachTheHostOrTheInternetOrChangeTheCache() throws Exception {
        Path project = Path.of("..").toAbsolutePath().normalize();
        Path runs = Files.createDirectories(project.resolve("runs"));
        String probe = """
                import static org.junit.jupiter.api.Assertions.*;
                import java.net.*;
                import java.nio.file.*;
                import org.junit.jupiter.api.Test;
                class ProbeTest {
                    @Test void blocked() {
                        assertThrows(Exception.class, () -> new Socket("1.1.1.1", 443).close());
                        assertThrows(Exception.class, () -> new Socket("host.docker.internal", 8080).close());
                        assertThrows(Exception.class, () -> new Socket("localhost", 8080).close());
                        assertThrows(Exception.class, () -> Files.writeString(Path.of("/m2/probe.txt"), "x"));
                        assertFalse(Files.exists(Path.of("/var/run/docker.sock")));
                        assertTrue(System.getenv().keySet().stream().noneMatch(n -> n.startsWith("AWS")));
                    }
                    @Test void mockitoWorks() {
                        var list = org.mockito.Mockito.spy(new java.util.ArrayList<String>());
                        org.mockito.Mockito.doReturn(7).when(list).size();
                        assertEquals(7, list.size());
                    }
                }
                """;
        var workspace = new SandboxWorkspace(project.resolve("target"), runs, "docker");
        var result = workspace.build("sandbox-test", Map.of("src/test/java/ProbeTest.java", probe));
        assertTrue(result.passed(), result.log() + Files.readString(runs.resolve("sandbox-test/build.log")));
        assertTrue(result.diff().contains("ProbeTest"), result.diff());
        workspace.discard("sandbox-test");
        assertFalse(Files.exists(runs.resolve("sandbox-test/git")), "read-only git files must be removable");
    }
}

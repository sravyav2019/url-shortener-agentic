package dev.sravyav.orchestrator;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/**
 * Applies files to a throw-away copy and runs a fixed Maven command under macOS sandbox-exec:
 * no network beyond localhost, no access to the home directory except the copy and the Maven cache.
 * This limits damage; it is not a hardened sandbox.
 */
public class SandboxWorkspace implements Workspace {
    private static final java.util.regex.Pattern DETAIL =
            java.util.regex.Pattern.compile("\\s*(symbol:|location:|required:|found:|reason:|Caused by:)");
    private final Path target;
    private final Path runs;
    private final Path home = Path.of(System.getProperty("user.home"));

    private final Map<String, Process> running = new java.util.concurrent.ConcurrentHashMap<>();

    public SandboxWorkspace(Path target, Path runs) {
        this.target = target;
        this.runs = runs;
    }

    @Override
    public Map<String, String> sources() {
        var files = new TreeMap<String, String>();
        try (var walk = Files.walk(target)) {
            for (Path p : walk.filter(Files::isRegularFile).toList()) {
                String name = target.relativize(p).toString();
                if (name.startsWith("src/") || name.equals("pom.xml") || name.equals("README.md")) {
                    files.put(name, Files.readString(p));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return files;
    }

    @Override
    public synchronized Result build(String runId, Map<String, String> files) {
        try {
            discard(runId);
            Path run = runs.resolve(runId);
            Path work = Files.createDirectories(run.resolve("work"));
            for (var e : sources().entrySet()) write(work, e.getKey(), e.getValue());

            // The git directory sits outside the sandboxed folder, so generated code cannot tamper with it.
            Path git = run.resolve("git");
            git(git, work, "init", "-q");
            git(git, work, "add", "-A");
            git(git, work, "-c", "user.name=runner", "-c", "user.email=runner@localhost", "commit", "-qm", "base");
            for (var e : files.entrySet()) write(work, e.getKey(), e.getValue());
            git(git, work, "add", "-A");
            String diff = git(git, work, "diff", "--cached");

            Files.createDirectories(work.resolve("tmp"));
            Path settings = Files.writeString(work.resolve("tmp/settings.xml"), "<settings/>");
            Path profile = Files.writeString(run.resolve("sandbox.sb"), profile(work.toRealPath()));
            var command = List.of("/usr/bin/sandbox-exec", "-f", profile.toString(), mvn(), "-o", "-B",
                    "-s", settings.toString(), "-gs", settings.toString(),
                    "-Dmaven.repo.local=" + home.resolve(".m2/repository"),
                    "-Djansi.tmpdir=" + work.resolve("tmp"),
                    "-Daether.syncContext.named.factory=rwlock-local", "-DargLine=" + mockitoAgent(),
                    "-f", work.resolve("pom.xml").toString(), "test");
            Path log = run.resolve("build.log");
            var builder = new ProcessBuilder(command).directory(work.toFile()).redirectErrorStream(true)
                    .redirectOutput(log.toFile());
            builder.environment().clear(); // no AWS variables or tokens reach generated code
            builder.environment().put("PATH", "/usr/bin:/bin");
            builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
            builder.environment().put("TMPDIR", work.resolve("tmp").toString());
            builder.environment().put("HOME", work.toString());
            // macOS sandbox rules do not match IPv4-mapped localhost addresses, so use plain IPv4.
            builder.environment().put("JAVA_TOOL_OPTIONS", "-Djava.net.preferIPv4Stack=true");
            Process process = builder.start();
            running.put(runId, process);
            if (!process.waitFor(5, TimeUnit.MINUTES)) {
                stop(runId);
                return new Result(false, "Build timed out after 5 minutes", diff);
            }
            return new Result(process.exitValue() == 0, excerpt(Files.readString(log)), diff);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Build cancelled", e);
        }
    }

    @Override
    public void stop(String runId) {
        Process process = running.remove(runId);
        if (process != null && process.isAlive()) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
        }
    }

    String profile(Path work) {
        return """
                (version 1)
                (allow default)
                (deny network*)
                (allow network-bind (local ip "*:*"))
                (allow network-inbound (local ip "localhost:*"))
                (allow network-outbound (remote ip "localhost:*"))
                (deny network-outbound (remote ip "localhost:8010") (remote ip "localhost:8080") (remote ip "localhost:11434"))
                (deny file-read* (subpath "%1$s"))
                (allow file-read-metadata (subpath "%1$s"))
                (allow file-read* (subpath "%2$s") (subpath "%1$s/.m2/repository"))
                (deny file-write* (subpath "%1$s"))
                (allow file-write* (subpath "%2$s"))
                (deny mach-lookup (global-name "com.apple.SecurityServer") (global-name "com.apple.securityd"))
                """.formatted(home, work);
    }

    /**
     * Mockito normally attaches itself to the running JVM, which the sandbox blocks. Loading it when the test JVM
     * starts needs no extra permission.
     */
    private String mockitoAgent() throws IOException {
        Path versions = home.resolve(".m2/repository/org/mockito/mockito-core");
        if (!Files.isDirectory(versions)) return "";
        try (var list = Files.list(versions)) {
            return list.filter(v -> v.getFileName().toString().matches("\\d+(\\.\\d+)*"))
                    .map(v -> v.resolve("mockito-core-" + v.getFileName() + ".jar"))
                    .filter(Files::exists)
                    .max(Comparator.comparing(SandboxWorkspace::version, java.util.Arrays::compare))
                    .map(jar -> "-javaagent:" + jar).orElse("");
        }
    }

    private static int[] version(Path jar) {
        return java.util.Arrays.stream(jar.getParent().getFileName().toString().split("\\."))
                .mapToInt(Integer::parseInt).toArray();
    }

    private static String mvn() {
        return Files.exists(Path.of("/opt/homebrew/bin/mvn")) ? "/opt/homebrew/bin/mvn" : "/usr/local/bin/mvn";
    }

    /** Keeps the errors and the compiler's detail lines: "cannot find symbol" is no help without the symbol. */
    static String excerpt(String log) {
        var important = log.lines().filter(l -> l.contains("ERROR") || l.contains("FAIL") || l.contains("Tests run")
                || l.contains("BUILD") || DETAIL.matcher(l).lookingAt()).limit(160).toList();
        return String.join("\n", important);
    }

    private static String git(Path gitDir, Path work, String... args) throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of("git", "--git-dir=" + gitDir, "--work-tree=" + work,
                "-c", "core.hooksPath=/dev/null"));
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        if (process.waitFor() != 0) throw new IllegalStateException("git failed: " + output);
        return output;
    }

    private static void write(Path root, String name, String content) throws IOException {
        Path file = root.resolve(name).normalize();
        if (!file.startsWith(root)) throw new IllegalArgumentException("Path escapes the workspace: " + name);
        for (Path p = file; !p.equals(root); p = p.getParent()) {
            if (Files.isSymbolicLink(p)) throw new IllegalArgumentException("Symbolic link in path: " + name);
        }
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Override
    public void discard(String runId) {
        for (String part : List.of("work", "git")) {
            Path dir = runs.resolve(runId).resolve(part);
            if (!Files.exists(dir)) continue;
            try (var walk = Files.walk(dir)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Override
    public void promote(Map<String, String> files) {
        try {
            for (var e : files.entrySet()) write(target, e.getKey(), e.getValue());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

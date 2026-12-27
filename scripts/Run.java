import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.*;
import java.util.*;

/**
 * Starts and stops everything on Windows, macOS or Linux. Needs only a JDK to run:
 *
 *   java scripts/Run.java start [--aws] [--no-web] [--target=FOLDER]
 *   java scripts/Run.java stop
 *
 * By default all data is kept in DynamoDB Local in Docker, so no AWS account is needed. With --aws the
 * applications use AWS DynamoDB as configured in their application.properties.
 */
public class Run {
    static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");
    static final String MAVEN_IMAGE = "maven:3.9-eclipse-temurin-21";   // same names as in SandboxWorkspace
    static final String DYNAMODB_IMAGE = "amazon/dynamodb-local";
    static final String JAVA = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    static final Path ROOT = root();
    static final Path RUNS = ROOT.resolve("runs");

    public static void main(String[] args) throws Exception {
        var options = new HashSet<>(Arrays.asList(args));
        if (options.contains("stop")) {
            stop();
        } else if (options.contains("start")) {
            String target = options.stream().filter(o -> o.startsWith("--target=")).map(o -> o.substring(9))
                    .findFirst().orElse("target");
            start(options.contains("--aws"), !options.contains("--no-web"), ROOT.resolve(target).normalize());
        } else {
            System.out.println("usage: java scripts/Run.java start [--aws] [--no-web] [--target=FOLDER] | stop");
        }
    }

    static Path root() {
        Path here = Path.of("").toAbsolutePath();
        while (here != null && !Files.exists(here.resolve("scripts/Run.java"))) here = here.getParent();
        if (here == null) throw new IllegalStateException("Run this from inside the project folder");
        return here;
    }

    /** target is the project the agents change and the shortener is built from. */
    static void start(boolean aws, boolean web, Path target) throws Exception {
        check(Files.exists(target.resolve("pom.xml")), "No pom.xml in " + target);
        check(Runtime.version().feature() >= 21, "JDK 21 or newer is needed, this is " + Runtime.version());
        check(quiet(command("docker", "info")) == 0, "Docker is not running");
        check(quiet(command("mvn", "-v")) == 0, "Maven (mvn) is not on the PATH");
        if (web) check(quiet(command("npm", "-v")) == 0, "Node.js (npm) is not on the PATH, or use --no-web");
        Files.createDirectories(RUNS);

        for (String image : List.of(DYNAMODB_IMAGE, MAVEN_IMAGE)) {
            if (quiet(command("docker", "image", "inspect", image)) != 0) run(ROOT, command("docker", "pull", image));
        }
        fillMavenCache();

        var env = new HashMap<String, String>();
        if (!aws) env.put("APP_DYNAMODB_ENDPOINT", "http://localhost:" + database());

        if (!alive("shortener")) {
            run(ROOT, command("mvn", "-q", "-B", "-f", target.resolve("pom.xml").toString(), "-DskipTests", "package"));
            // Run a copy: Windows locks a running jar, which would block the next build.
            Files.copy(target.resolve("target/shortener-0.1.0.jar"), RUNS.resolve("shortener.jar"),
                    StandardCopyOption.REPLACE_EXISTING);
            var shortener = new HashMap<>(env);
            shortener.put("SERVER_ADDRESS", "127.0.0.1"); // it has no login
            var command = new ArrayList<>(List.of(JAVA, "-jar", RUNS.resolve("shortener.jar").toString()));
            if (aws) {
                command.add("--app.dynamodb.endpoint=");
                shortener.putIfAbsent("AWS_PROFILE", System.getenv().getOrDefault("AWS_PROFILE", "dev"));
            }
            launch("shortener", ROOT, command, shortener);
        }
        if (!alive("orchestrator")) {
            run(ROOT, command("mvn", "-q", "-B", "-f", "orchestrator/pom.xml", "-DskipTests", "package"));
            Files.copy(ROOT.resolve("orchestrator/target/orchestrator-0.1.0.jar"), RUNS.resolve("orchestrator.jar"),
                    StandardCopyOption.REPLACE_EXISTING);
            launch("orchestrator", ROOT.resolve("orchestrator"),
                    List.of(JAVA, "-jar", RUNS.resolve("orchestrator.jar").toString(),
                            "--app.target-dir=" + target), env);
        }
        if (web && !alive("web")) {
            Path dir = ROOT.resolve("web");
            if (!Files.exists(dir.resolve("node_modules"))) run(dir, command("npm", "install"));
            launch("web", dir, command("npm", "start", "--", "--host", "127.0.0.1"), Map.of("NG_CLI_ANALYTICS", "false"));
        }

        await("shortener", "http://localhost:8081/actuator/health", 60);
        await("orchestrator", "http://localhost:8080/api/metrics", 90);
        if (web) await("web", "http://localhost:4200", 180);
        System.out.println("""

                Shortener API : http://localhost:8081
                Orchestrator  : http://localhost:8080""");
        if (web) System.out.println("Dashboard     : http://localhost:4200");
        System.out.println("Agents change : " + target);
        System.out.println("Reviewer token: " + RUNS.resolve("reviewer-token") + " (paste into the Token box)");
        System.out.println("Stop with     : java scripts/Run.java stop");
    }

    /** DynamoDB Local with its data in a Docker volume, on whatever local port is free. */
    static String database() throws Exception {
        if (quiet(command("docker", "start", "orc-data")) != 0) {
            run(ROOT, command("docker", "run", "-d", "--name", "orc-data", "--user", "root",
                    "-p", "127.0.0.1::8000", "-v", "orc-data:/data", DYNAMODB_IMAGE,
                    "-jar", "DynamoDBLocal.jar", "-sharedDb", "-dbPath", "/data"));
        }
        String mapping = capture(command("docker", "port", "orc-data", "8000")).lines().findFirst().orElseThrow();
        return mapping.substring(mapping.lastIndexOf(':') + 1).trim();
    }

    /** The sandbox has no internet, so everything the shortener's tests need is downloaded once, in a container. */
    static void fillMavenCache() throws Exception {
        var pom = new java.util.zip.CRC32();
        pom.update(Files.readAllBytes(ROOT.resolve("target/pom.xml")));
        String ready = "/m2/.ready-" + Long.toHexString(pom.getValue());
        if (quiet(command("docker", "run", "--rm", "-v", "orc-m2:/m2", "--entrypoint", "test", MAVEN_IMAGE,
                "-f", ready)) == 0) return;
        System.out.println("first start or new pom.xml: filling the sandbox Maven cache by running the shortener tests (a few minutes)");
        quiet(command("docker", "rm", "-f", "orc-prime-db", "orc-prime"));
        run(ROOT, command("docker", "run", "-d", "--name", "orc-prime-db", DYNAMODB_IMAGE));
        try {
            run(ROOT, command("docker", "run", "--rm", "--name", "orc-prime", "--network", "container:orc-prime-db",
                    "--mount", "type=bind,source=" + ROOT.resolve("target") + ",target=/src,readonly",
                    "-v", "orc-m2:/m2", "--entrypoint", "sh", MAVEN_IMAGE, "-c",
                    "mkdir /tmp/w && cp -r /src/pom.xml /src/src /tmp/w && cd /tmp/w"
                            + " && mvn -q -B -Dmaven.repo.local=/m2 test > /tmp/test.log 2>&1"
                            + " && touch " + ready + " || { tail -n 60 /tmp/test.log; exit 1; }"));
        } finally {
            quiet(command("docker", "rm", "-f", "orc-prime-db"));
        }
    }

    static void stop() throws Exception {
        for (String name : List.of("web", "orchestrator", "shortener")) {
            var process = find(name);
            if (process.isPresent()) {
                process.get().descendants().forEach(ProcessHandle::destroy);
                process.get().destroy();
                System.out.println("stopped " + name);
            }
            Files.deleteIfExists(RUNS.resolve(name + ".pid"));
        }
        if (quiet(command("docker", "stop", "orc-data")) == 0) System.out.println("stopped database (data is kept)");
    }

    static void launch(String name, Path dir, List<String> command, Map<String, String> env) throws IOException {
        var builder = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true)
                .redirectOutput(RUNS.resolve(name + ".log").toFile());
        builder.environment().putAll(env);
        Process process = builder.start();
        // The start time guards against stopping an unrelated process that later gets the same id.
        long started = process.info().startInstant().map(java.time.Instant::toEpochMilli).orElse(0L);
        Files.writeString(RUNS.resolve(name + ".pid"), process.pid() + " " + started);
        System.out.println("started " + name);
    }

    static Optional<ProcessHandle> find(String name) throws IOException {
        Path file = RUNS.resolve(name + ".pid");
        if (!Files.exists(file)) return Optional.empty();
        String[] saved = Files.readString(file).trim().split(" ");
        return ProcessHandle.of(Long.parseLong(saved[0])).filter(p ->
                p.info().startInstant().map(java.time.Instant::toEpochMilli).orElse(0L) == Long.parseLong(saved[1]));
    }

    static boolean alive(String name) throws IOException {
        boolean alive = find(name).isPresent();
        if (alive) System.out.println(name + " already running");
        return alive;
    }

    static void await(String name, String url, int seconds) throws Exception {
        for (int i = 0; i < seconds; i++) {
            check(find(name).isPresent(), name + " stopped, see " + RUNS.resolve(name + ".log"));
            try {
                var connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
                connection.setConnectTimeout(2000);
                connection.setReadTimeout(5000);
                if (connection.getResponseCode() < 500) return;
            } catch (IOException notYet) {
                // still starting
            }
            Thread.sleep(1000);
        }
        check(false, name + " did not start, see " + RUNS.resolve(name + ".log"));
    }

    /** mvn and npm are .cmd scripts on Windows, which only cmd can start. */
    static List<String> command(String... parts) {
        var command = new ArrayList<String>();
        if (WINDOWS && (parts[0].equals("mvn") || parts[0].equals("npm"))) command.addAll(List.of("cmd", "/c"));
        command.addAll(List.of(parts));
        return command;
    }

    static void run(Path dir, List<String> command) throws Exception {
        int exit = new ProcessBuilder(command).directory(dir.toFile()).inheritIO().start().waitFor();
        check(exit == 0, "failed: " + String.join(" ", command));
    }

    static int quiet(List<String> command) throws InterruptedException {
        try {
            return new ProcessBuilder(command).directory(ROOT.toFile())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start().waitFor();
        } catch (IOException missing) {
            return -1;
        }
    }

    static String capture(List<String> command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        check(process.waitFor() == 0, output);
        return output;
    }

    static void check(boolean ok, String message) {
        if (!ok) {
            System.err.println(message);
            System.exit(1);
        }
    }
}

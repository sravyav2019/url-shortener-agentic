package dev.sravyav.orchestrator;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineTest {
    @TempDir Path dir;
    FakeStore store = new FakeStore();
    FakeWorkspace workspace = new FakeWorkspace();
    String question = "";
    boolean modelDown;
    Engine engine;

    @BeforeEach
    void setUp() {
        Models models = (mode, scenario, agent, attempt, system, user) -> {
            if (modelDown) throw new IllegalStateException("model down");
            return switch (agent) {
                case "requirements" -> "{\"summary\":\"s\",\"acceptanceCriteria\":[\"a\"],\"questions\":["
                        + (user.contains("clarification") ? "" : question) + "]}";
                case "architecture" -> "{\"design\":\"d\",\"apiContract\":\"c\"}";
                case "impact" -> "{\"affectedFiles\":[]}";
                case "plan" -> "{\"tasks\":[{\"id\":\"T1\",\"dependsOn\":[]}]}";
                case "code" -> "{\"files\":[{\"path\":\"src/main/java/A.java\",\"content\":\"class A {}\"}]}";
                case "tests" -> "{\"files\":[{\"path\":\"src/test/java/ATest.java\",\"content\":\"class ATest {}\"}]}";
                case "docs" -> "{\"files\":[{\"path\":\"README.md\",\"content\":\"# x\"}]}";
                default -> "{\"findings\":[],\"rollback\":\"revert\"}";
            };
        };
        engine = new Engine(store, workspace, models, dir);
    }

    @Test
    void localModeWritesOneSourceFilePerCall() throws Exception {
        var asked = Collections.synchronizedList(new ArrayList<String>());
        Models models = (mode, scenario, agent, attempt, system, user) -> switch (agent) {
            case "requirements" -> "{\"summary\":\"s\",\"acceptanceCriteria\":[\"a\"],\"questions\":[]}";
            case "architecture" -> "{\"design\":\"d\",\"apiContract\":\"c\"}";
            case "impact" -> "{\"affectedFiles\":[{\"path\":\"src/main/java/A.java\",\"change\":\"create\"},"
                    + "{\"path\":\"src/main/java/B.java\",\"change\":\"create\"},"
                    + "{\"path\":\"src/main/java/Old.java\",\"change\":\"modify\"}]}";
            case "plan" -> "{\"tasks\":[{\"id\":\"T1\",\"dependsOn\":[]}]}";
            case "code" -> {
                String path = user.substring(user.lastIndexOf(": ") + 2);
                asked.add(path);
                // Like a small model: sends B along with A, and never sends the file it was asked to modify.
                String sent = path.endsWith("Old.java") ? "src/main/java/A.java" : path;
                yield "{\"files\":[{\"path\":\"" + sent + "\",\"content\":\"x\"},"
                        + "{\"path\":\"src/main/java/B.java\",\"content\":\"x\"}]}";
            }
            case "tests" -> "{\"files\":[{\"path\":\"src/test/java/ATest.java\",\"content\":\"y\"}]}";
            case "docs" -> "{\"files\":[{\"path\":\"README.md\",\"content\":\"# x\"}]}";
            default -> "{\"findings\":[],\"rollback\":\"revert\"}";
        };
        workspace.sources = Map.of("src/main/java/Old.java", "old");
        engine = new Engine(store, workspace, models, dir);
        var run = engine.start("build it", "t", "local", false);
        await(run, Run.Status.WAITING_APPROVAL);
        approve(run, "plan");
        await(run, Run.Status.WAITING_APPROVAL);
        assertEquals(List.of("src/main/java/A.java", "src/main/java/Old.java"), asked);
        approve(run, "release");
        assertTrue(workspace.promoted.containsKey("src/main/java/B.java"));
        assertFalse(workspace.promoted.containsKey("src/main/java/Old.java"));
    }

    @Test
    void buildExcerptKeepsTheMissingSymbol() {
        String excerpt = SandboxWorkspace.excerpt("""
                [INFO] Compiling 5 source files
                [ERROR] /work/src/main/java/A.java:[31,53] cannot find symbol
                  symbol:   variable Map
                  location: class A
                [ERROR] /work/src/main/java/A.java:[25,25] method f cannot be applied to given types;
                  required: java.lang.String
                  found:    no arguments
                """);
        assertTrue(excerpt.contains("symbol:   variable Map"));
        assertTrue(excerpt.contains("required: java.lang.String"));
        assertFalse(excerpt.contains("Compiling"));
    }

    @Test
    void graphRejectsCyclesAndMissingDependencies() {
        assertThrows(IllegalArgumentException.class,
                () -> new Graph(Map.of("a", List.of("b"), "b", List.of("a"))));
        assertThrows(IllegalArgumentException.class, () -> new Graph(Map.of("a", List.of("nope"))));
    }

    @Test
    void joinWaitsForEveryPredecessor() {
        var run = new Run();
        var graph = Graph.sdlc();
        graph.dependencies().keySet().forEach(n -> run.nodes.put(n, new Run.Node()));
        run.nodes.get("requirements").state = Run.State.SUCCEEDED;
        assertEquals(List.of("architecture", "impact"), graph.ready(run));
        run.nodes.get("architecture").state = Run.State.SUCCEEDED;
        run.nodes.get("impact").state = Run.State.RUNNING;
        assertTrue(graph.ready(run).isEmpty());
    }

    @Test
    void twoApprovalsThenFilesAreApplied() throws Exception {
        var run = engine.start("build it", "t", "live", false);
        await(run, Run.Status.WAITING_APPROVAL);
        assertTrue(workspace.promoted.isEmpty());
        approve(run, "plan");
        await(run, Run.Status.WAITING_APPROVAL);
        assertTrue(workspace.promoted.isEmpty(), "nothing is applied before release approval");
        approve(run, "release");
        assertEquals(Run.Status.SUCCEEDED, run.status);
        assertEquals(Set.of("README.md", "src/main/java/A.java", "src/test/java/ATest.java"),
                workspace.promoted.keySet());
        assertEquals(1.0, engine.metrics().get("successRate"));
    }

    @Test
    void approvalForAnOldPlanIsRejected() throws Exception {
        var run = engine.start("expire after 30 days", "t", "live", false);
        await(run, Run.Status.WAITING_APPROVAL);
        int oldRevision = run.revision;
        String oldHash = engine.planHash(run);
        engine.change(run.id, "expire after 7 days");
        await(run, Run.Status.WAITING_APPROVAL);
        assertThrows(IllegalStateException.class,
                () -> engine.decide(run.id, "plan", true, "sravyav", "ok", oldRevision, oldHash));
        assertEquals(2, run.revision);
    }

    @Test
    void agentsCannotApproveAndRejectionStops() throws Exception {
        var run = engine.start("build it", "t", "live", false);
        await(run, Run.Status.WAITING_APPROVAL);
        assertThrows(IllegalStateException.class,
                () -> engine.decide(run.id, "plan", true, "plan", "self", run.revision, engine.planHash(run)));
        engine.decide(run.id, "plan", false, "sravyav", "no", run.revision, engine.planHash(run));
        assertEquals(Run.Status.CANCELLED, run.status);
        assertTrue(workspace.promoted.isEmpty());
    }

    @Test
    void ambiguousRequirementPausesUntilAnswered() throws Exception {
        question = "\"how long?\"";
        var run = engine.start("make links expire", "t", "live", false);
        await(run, Run.Status.WAITING_INPUT);
        engine.clarify(run.id, "30 days");
        await(run, Run.Status.WAITING_APPROVAL);
    }

    @Test
    void failedBuildIsRepaired() throws Exception {
        workspace.failures = 1;
        var run = engine.start("build it", "t", "live", false);
        await(run, Run.Status.WAITING_APPROVAL);
        approve(run, "plan");
        await(run, Run.Status.WAITING_APPROVAL);
        assertEquals(1, run.repairs);
        assertEquals(2, run.nodes.get("code").attempts);
    }

    @Test
    void localRepairRewritesOnlyTheFileTheBuildNames() throws Exception {
        var asked = Collections.synchronizedList(new ArrayList<String>());
        Models models = (mode, scenario, agent, attempt, system, user) -> switch (agent) {
            case "requirements" -> "{\"summary\":\"s\",\"acceptanceCriteria\":[\"a\"],\"questions\":[]}";
            case "architecture" -> "{\"design\":\"d\",\"apiContract\":\"c\"}";
            case "impact" -> "{\"affectedFiles\":[{\"path\":\"src/main/java/A.java\",\"change\":\"create\"},"
                    + "{\"path\":\"src/main/java/B.java\",\"change\":\"create\"}]}";
            case "plan" -> "{\"tasks\":[{\"id\":\"T1\",\"dependsOn\":[]}]}";
            case "code" -> {
                String path = user.substring(user.lastIndexOf(": ") + 2);
                asked.add(path);
                yield "{\"files\":[{\"path\":\"" + path + "\",\"content\":\"x\"}]}";
            }
            case "tests" -> "{\"files\":[{\"path\":\"src/test/java/ATest.java\",\"content\":\"y\"}]}";
            case "docs" -> "{\"files\":[{\"path\":\"README.md\",\"content\":\"# x\"}]}";
            default -> "{\"findings\":[],\"rollback\":\"revert\"}";
        };
        workspace.failures = 1;
        workspace.log = "[ERROR] /work/src/main/java/B.java:[1,1] invalid method declaration";
        engine = new Engine(store, workspace, models, dir);
        var run = engine.start("build it", "t", "local", false);
        await(run, Run.Status.WAITING_APPROVAL);
        approve(run, "plan");
        await(run, Run.Status.WAITING_APPROVAL);
        assertEquals(List.of("src/main/java/A.java", "src/main/java/B.java", "src/main/java/B.java"), asked);
        approve(run, "release");
        assertTrue(workspace.promoted.keySet().containsAll(List.of("src/main/java/A.java", "src/main/java/B.java")));
    }

    @Test
    void repairKeepsFilesItDoesNotSendAgain() throws Exception {
        var prompts = Collections.synchronizedList(new ArrayList<String>());
        Models models = (mode, scenario, agent, attempt, system, user) -> switch (agent) {
            case "requirements" -> "{\"summary\":\"s\",\"acceptanceCriteria\":[\"a\"],\"questions\":[]}";
            case "architecture" -> "{\"design\":\"d\",\"apiContract\":\"c\"}";
            case "impact" -> "{\"affectedFiles\":[{\"path\":\"src/main/java/A.java\",\"change\":\"create\"}]}";
            case "plan" -> "{\"tasks\":[{\"id\":\"T1\",\"dependsOn\":[]}]}";
            case "code" -> {
                prompts.add(user);
                String path = prompts.size() == 1 ? "src/main/java/A.java" : "src/main/java/Missing.java";
                yield "{\"files\":[{\"path\":\"" + path + "\",\"content\":\"x\"}]}";
            }
            case "tests" -> "{\"files\":[{\"path\":\"src/test/java/ATest.java\",\"content\":\"y\"}]}";
            case "docs" -> "{\"files\":[{\"path\":\"README.md\",\"content\":\"# x\"}]}";
            default -> "{\"findings\":[],\"rollback\":\"revert\"}";
        };
        workspace.failures = 1;
        engine = new Engine(store, workspace, models, dir);
        var run = engine.start("build it", "t", "claude", false);
        assertEquals("claude", run.mode);
        await(run, Run.Status.WAITING_APPROVAL);
        approve(run, "plan");
        await(run, Run.Status.WAITING_APPROVAL);
        assertEquals(2, prompts.size()); // one call per attempt, not one per file
        assertTrue(prompts.get(1).contains("add its file"));
        approve(run, "release");
        assertTrue(workspace.promoted.keySet().containsAll(
                List.of("src/main/java/A.java", "src/main/java/Missing.java")));
    }

    @Test
    void repairMayLeaveFilesUnchangedWhenTheyAreNotTheCause() throws Exception {
        Models models = (mode, scenario, agent, attempt, system, user) -> switch (agent) {
            case "requirements" -> "{\"summary\":\"s\",\"acceptanceCriteria\":[\"a\"],\"questions\":[]}";
            case "architecture" -> "{\"design\":\"d\",\"apiContract\":\"c\"}";
            case "impact" -> "{\"affectedFiles\":[]}";
            case "plan" -> "{\"tasks\":[{\"id\":\"T1\",\"dependsOn\":[]}]}";
            case "code" -> user.contains("failed build") ? "{\"files\":[],\"notes\":\"not my code\"}"
                    : "{\"files\":[{\"path\":\"src/main/java/A.java\",\"content\":\"x\"}]}";
            case "tests" -> "{\"files\":[{\"path\":\"src/test/java/ATest.java\",\"content\":\"y\"}]}";
            default -> throw new IllegalStateException("not reached");
        };
        workspace.failures = Engine.REPAIRS + 1;
        engine = new Engine(store, workspace, models, dir);
        var run = engine.start("build it", "t", "claude", false);
        await(run, Run.Status.WAITING_APPROVAL);
        approve(run, "plan");
        await(run, Run.Status.ROLLED_BACK); // unchanged replies still use up the repair limit
        assertTrue(engine.artifact(run, "code").contains("A.java"));
        assertEquals(Engine.REPAIRS, store.events(run.id).stream().filter(e -> "UNCHANGED".equals(e.get("to"))).count());
    }

    @Test
    void claudeCommandUsesOnlyTheLoginAndRejectsUnfinishedReplies() {
        var environment = new HashMap<>(Map.of("ANTHROPIC_API_KEY", "k", "CLAUDE_CODE_USE_BEDROCK", "1", "PATH", "/bin"));
        Models.Default.keepOnlyLogin(environment);
        assertEquals(Map.of("PATH", "/bin"), environment);
        assertEquals("{}", Models.Default.cliReply("{\"is_error\":false,\"stop_reason\":\"end_turn\",\"result\":\"{}\"}"));
        assertThrows(IllegalStateException.class, () -> Models.Default.cliReply(
                "{\"is_error\":true,\"stop_reason\":\"end_turn\",\"result\":\"usage limit reached\"}"));
        assertThrows(IllegalStateException.class, () -> Models.Default.cliReply(
                "{\"is_error\":false,\"stop_reason\":\"max_tokens\",\"result\":\"{\"}"));
    }

    @Test
    void persistentFailureRollsBack() throws Exception {
        workspace.failures = Engine.REPAIRS + 1;
        var run = engine.start("build it", "t", "live", false);
        await(run, Run.Status.WAITING_APPROVAL);
        approve(run, "plan");
        await(run, Run.Status.ROLLED_BACK);
        assertTrue(workspace.discarded);
        assertTrue(workspace.promoted.isEmpty());
    }

    @Test
    void modelOutageStopsAfterThreeAttemptsAndAllowsManualRetry() throws Exception {
        modelDown = true;
        var run = engine.start("build it", "t", "live", false);
        await(run, Run.Status.FAILED);
        assertEquals(3, store.events(run.id).stream().filter(e -> "RETRY".equals(e.get("to"))).count());
        modelDown = false;
        engine.retry(run.id, "live");
        await(run, Run.Status.WAITING_APPROVAL);
    }

    @Test
    void cancelledRunStaysCancelled() throws Exception {
        var run = engine.start("build it", "t", "live", false);
        await(run, Run.Status.WAITING_APPROVAL);
        engine.cancel(run.id);
        assertEquals(Run.Status.CANCELLED, run.status);
        assertThrows(IllegalStateException.class,
                () -> engine.decide(run.id, "plan", true, "sravyav", "ok", run.revision, engine.planHash(run)));
    }

    @Test
    void pathAndContentPoliciesBlockUnsafeOutput() {
        var bad = List.of(
                "{\"files\":[{\"path\":\"pom.xml\",\"content\":\"x\"}]}",
                "{\"files\":[{\"path\":\"src/main/../../pom.xml\",\"content\":\"x\"}]}",
                "{\"files\":[{\"path\":\"src/main/java/A.java\",\"content\":\"new ProcessBuilder()\"}]}");
        bad.forEach(json -> assertThrows(IllegalArgumentException.class,
                () -> Agents.check("code", Json.object(json), Map.of())));
    }

    private void approve(Run run, String node) {
        engine.decide(run.id, node, true, "sravyav", "reviewed", run.revision, engine.planHash(run));
    }

    private static void await(Run run, Run.Status status) throws InterruptedException {
        for (int i = 0; i < 1500; i++) {
            synchronized (run) {
                if (run.status == status && run.nodes.values().stream().noneMatch(n -> n.state == Run.State.RUNNING)) {
                    return;
                }
            }
            Thread.sleep(20);
        }
        fail("Expected " + status + " but was " + run.status);
    }

    static class FakeStore implements Store {
        final Map<String, String> runs = new ConcurrentHashMap<>();
        final List<Map<String, Object>> events = Collections.synchronizedList(new ArrayList<>());

        public void save(Run run, Map<String, Object> event) {
            runs.put(run.id, Json.write(run));
            events.add(event);
        }
        public Run load(String id) {
            return runs.containsKey(id) ? Json.read(runs.get(id), Run.class) : null;
        }
        public List<Run> all() {
            return runs.values().stream().map(v -> Json.read(v, Run.class)).toList();
        }
        public List<Map<String, Object>> events(String id) {
            synchronized (events) {
                return events.stream().filter(e -> id.equals(e.get("runId"))).toList();
            }
        }
    }

    static class FakeWorkspace implements Workspace {
        int failures;
        String log = "Tests run: 1, Failures: 1";
        boolean discarded;
        final Map<String, String> promoted = new TreeMap<>();

        Map<String, String> sources = Map.of();
        public Map<String, String> sources() {
            return sources;
        }
        public Result build(String id, Map<String, String> files) {
            return failures-- > 0 ? new Result(false, log, "") : new Result(true, "ok", "");
        }
        public void discard(String id) {
            discarded = true;
        }
        public void promote(Map<String, String> files) {
            promoted.putAll(files);
        }
    }
}

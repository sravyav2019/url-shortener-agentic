package dev.sravyav.orchestrator;

import com.anthropic.errors.AnthropicServiceException;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The orchestrator. All state changes happen under the run's lock and are saved with an audit event;
 * slow work (model calls, builds) happens outside the lock on two worker threads.
 */
public class Engine {
    static final int MODEL_ATTEMPTS = 3;
    private static final Pattern SOURCE_PATH = Pattern.compile("src/main/[A-Za-z0-9_./-]+\\.java");
    static final int REPAIRS = 3;

    private final Store store;
    private final Workspace workspace;
    private final Models models;
    private final Path runsDir;
    private final Graph graph = Graph.sdlc();
    private static final Set<String> MODES = Set.of("live", "local", "claude", "replay");
    private final ExecutorService workers = Executors.newFixedThreadPool(2);
    private final Map<String, Run> cache = new ConcurrentHashMap<>();

    public Engine(Store store, Workspace workspace, Models models, Path runsDir) {
        this.store = store;
        this.workspace = workspace;
        this.models = models;
        this.runsDir = runsDir;
    }

    public Run start(String requirement, String scenario, String mode, boolean injectFailure) {
        if (requirement == null || requirement.isBlank() || requirement.length() > 4000) {
            throw new IllegalArgumentException("Requirement must be 1 to 4000 characters");
        }
        if (scenario == null || !scenario.matches("[a-z0-9-]{1,40}")) {
            throw new IllegalArgumentException("Scenario name: lower case letters, digits and hyphens");
        }
        var run = new Run();
        run.id = UUID.randomUUID().toString().substring(0, 8);
        run.requirement = requirement;
        run.scenario = scenario;
        run.mode = MODES.contains(mode) ? mode : "live";
        run.injectFailure = injectFailure;
        run.createdAt = System.currentTimeMillis();
        run.baseHash = Json.sha256(Json.write(workspace.sources()));
        graph.dependencies().keySet().forEach(n -> run.nodes.put(n, new Run.Node()));
        cache.put(run.id, run);
        synchronized (run) {
            audit(run, "user", null, "CREATED", requirement);
            drive(run);
        }
        return run;
    }

    public Run get(String id) {
        var run = cache.computeIfAbsent(id, store::load);
        if (run == null) throw new NoSuchElementException("No such run: " + id);
        return run;
    }

    /** After a restart, work that was in flight is queued again. */
    public void recover() {
        for (Run saved : store.all()) {
            var run = cache.computeIfAbsent(saved.id, id -> saved);
            synchronized (run) {
                run.nodes.forEach((id, node) -> {
                    if (node.state == Run.State.RUNNING) {
                        node.state = Run.State.PENDING;
                        audit(run, "engine", id, "PENDING", "interrupted by restart");
                    }
                });
                if (run.status == Run.Status.RUNNING) drive(run);
            }
        }
    }

    private void drive(Run run) {
        if (run.status != Run.Status.RUNNING) return;
        for (String id : graph.ready(run)) {
            var node = run.nodes.get(id);
            node.state = Run.State.RUNNING;
            node.attempts++;
            int revision = run.revision;
            audit(run, "engine", id, "RUNNING", "attempt " + node.attempts);
            workers.submit(() -> execute(run, id, revision));
        }
    }

    private void execute(Run run, String id, int revision) {
        try {
            if (id.equals("build")) {
                build(run, revision);
                return;
            }
            if (id.equals("release")) {
                complete(run, id, revision, releaseReport(run), "release checks passed");
                return;
            }
            var sources = workspace.sources();
            String reply = callModel(run, id, revision, sources);
            complete(run, id, revision, reply, "exit gate passed");
        } catch (Exception e) {
            fail(run, id, revision, e.getMessage());
        }
    }

    private String callModel(Run run, String id, int revision, Map<String, String> sources) throws Exception {
        String prompt = prompt(run, id, sources);
        int recording = run.nodes.get(id).attempts * 10 + (revision - 1) * 1000;
        if (id.equals("code") && "local".equals(run.mode)) {
            var planned = sourceFilesToWrite(run, sources);
            if (!planned.isEmpty()) return writeFileByFile(run, id, revision, sources, prompt, recording, planned);
        }
        boolean repair = run.nodes.get(id).feedback != null;
        String reply = ask(run, id, revision, recording, Agents.system(id), prompt, out -> {
            // On a repair the agent may say that its files are not the cause; the build then decides again.
            if (!repair || !out.path("files").isArray() || !out.path("files").isEmpty()) Agents.check(id, out, sources);
        });
        if (!repair) return reply;
        var answer = Json.object(reply);
        if (answer.path("files").isEmpty()) {
            synchronized (run) {
                audit(run, id, id, "UNCHANGED", "no file changed: " + answer.path("notes").asText());
            }
        }
        return withPreviousFiles(run, id, reply, sources);
    }

    /** A repair may send only the files it changed; the others stay as they were in the failed attempt. */
    private String withPreviousFiles(Run run, String id, String reply, Map<String, String> sources) {
        var files = new LinkedHashMap<String, JsonNode>();
        for (String version : List.of(artifact(run, id), reply)) {
            Json.object(version).path("files").forEach(f -> files.put(f.path("path").asText(), f));
        }
        String merged = Json.write(Map.of("files", files.values()));
        Agents.check(id, Json.object(merged), sources);
        return merged;
    }

    /**
     * Small local models lose their way in one long reply, so the developer is asked file by file. They often
     * send other files too: valid ones are kept, and a file that only needed changing may be left as it is.
     */
    private String writeFileByFile(Run run, String id, int revision, Map<String, String> sources, String prompt,
                                   int recording, Map<String, Boolean> planned) throws Exception {
        var written = new LinkedHashMap<String, JsonNode>();
        var received = new HashSet<String>();
        String feedback = run.nodes.get(id).feedback;
        if (feedback != null) {
            // A repair starts from the previous files and rewrites only those the build log names.
            Json.object(artifact(run, id)).path("files").forEach(f -> written.put(f.path("path").asText(), f));
            var failing = new LinkedHashMap<String, Boolean>();
            var named = SOURCE_PATH.matcher(feedback);
            while (named.find()) {
                if (written.containsKey(named.group())) failing.put(named.group(), true);
            }
            if (!failing.isEmpty()) planned = failing;
        }
        int call = 0;
        for (var file : planned.entrySet()) {
            String path = file.getKey();
            boolean mustExist = file.getValue();
            if (received.contains(path)) continue;
            var request = new StringBuilder(prompt);
            if (feedback == null && !written.isEmpty()) { // a repair prompt already lists the previous files
                request.append("\n<input name=\"files you already wrote\">").append(Json.write(written.values()))
                        .append("</input>");
            }
            request.append("\nAll files to write: ").append(String.join(", ", planned.keySet()))
                    .append(feedback == null ? "\nReply with only this one file: "
                            : "\nReply with this file and any missing class of yours that it needs: ").append(path);
            String reply = ask(run, id, revision, recording + ++call * 100_000, Agents.system(id), request.toString(), out -> {
                Agents.check(id, out, sources);
                boolean sent = out.get("files").valueStream().anyMatch(f -> path.equals(f.path("path").asText()));
                if (mustExist && !sent) throw new IllegalArgumentException("Reply is missing the file " + path);
            });
            for (var f : Json.object(reply).get("files")) {
                String name = f.path("path").asText();
                if (name.equals(path) || !written.containsKey(name)) {
                    written.put(name, f);
                    received.add(name);
                }
            }
            if (!written.containsKey(path)) {
                synchronized (run) {
                    audit(run, "engine", id, "UNCHANGED", "developer did not send " + path + "; kept as it is");
                }
            }
        }
        String merged = Json.write(Map.of("files", written.values()));
        Agents.check(id, Json.object(merged), sources);
        return merged;
    }

    /** Source files named by impact analysis, new ones first. The value says whether the file must be sent. */
    private Map<String, Boolean> sourceFilesToWrite(Run run, Map<String, String> sources) {
        var created = new LinkedHashMap<String, Boolean>();
        var modified = new LinkedHashMap<String, Boolean>();
        Json.object(artifact(run, "impact")).path("affectedFiles").forEach(f -> {
            String path = f.path("path").asText();
            if (!path.startsWith("src/main/")) return;
            if (sources.containsKey(path)) modified.put(path, false);
            else created.put(path, true);
        });
        created.putAll(modified);
        return created;
    }

    private String ask(Run run, String id, int revision, int recording, String system, String prompt,
                       Consumer<JsonNode> gate) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= MODEL_ATTEMPTS; attempt++) {
            synchronized (run) {
                if (run.status != Run.Status.RUNNING || run.revision != revision) {
                    throw new IllegalStateException("Run stopped or changed");
                }
            }
            try {
                String reply = models.complete(run.mode, run.scenario, id, recording + attempt, system, prompt);
                gate.accept(Json.object(reply));
                return Json.write(Json.object(reply));
            } catch (Exception e) {
                last = e;
                synchronized (run) {
                    audit(run, "engine", id, "RETRY", "attempt " + attempt + " failed: " + e.getMessage());
                }
                if (!retryable(e)) break;
                if (attempt < MODEL_ATTEMPTS) Thread.sleep(1000L * attempt * attempt);
            }
        }
        throw last;
    }

    /** A rejected request (bad input, no access) fails the same way every time; rate limits do not. */
    static boolean retryable(Exception e) {
        if (!(e instanceof AnthropicServiceException service)) return true;
        int status = service.statusCode();
        return status == 408 || status == 429 || status >= 500;
    }

    private String prompt(Run run, String id, Map<String, String> sources) {
        var text = new StringBuilder("<input name=\"requirement\">" + run.requirement + "</input>\n");
        run.clarifications.forEach(c -> text.append("<input name=\"clarification\">").append(c).append("</input>\n"));
        var needed = switch (id) {
            case "requirements" -> List.<String>of();
            case "architecture", "impact" -> List.of("requirements");
            case "plan" -> List.of("requirements", "architecture", "impact");
            case "code" -> List.of("requirements", "architecture", "impact", "plan");
            case "tests" -> List.of("requirements", "architecture");
            case "docs" -> List.of("requirements", "architecture", "code");
            default -> List.of("requirements", "architecture", "code", "tests", "build");
        };
        for (String n : needed) {
            text.append("<input name=\"").append(n).append("\">").append(artifact(run, n)).append("</input>\n");
        }
        // The test writer sees only the existing tests, never the new implementation.
        sources.forEach((path, content) -> {
            if (!id.equals("tests") || path.startsWith("src/test/")) {
                text.append("<input name=\"file ").append(path).append("\">").append(content).append("</input>\n");
            }
        });
        var feedback = run.nodes.get(id).feedback;
        if (feedback != null) {
            text.append("<input name=\"failed build of your previous attempt\">").append(feedback).append("</input>\n")
                    .append("If the log names a missing class that is yours, add its file. Files you do not send ")
                    .append("again are kept; none can be deleted.\nYour previous files were: ").append(artifact(run, id));
        }
        return text.toString();
    }

    private void build(Run run, int revision) {
        var files = changedFiles(run, "code", "tests");
        boolean inject;
        synchronized (run) {
            inject = run.injectFailure && run.repairs == 0;
        }
        if (inject) {
            files.put("src/test/java/InjectedFailureTest.java", """
                    import org.junit.jupiter.api.Test;
                    class InjectedFailureTest {
                        @Test void injectedFailure() { org.junit.jupiter.api.Assertions.fail("INJECTED demo failure"); }
                    }
                    """);
        }
        var result = workspace.build(run.id, files);
        synchronized (run) {
            if (stale(run, "build", revision)) return;
            var node = run.nodes.get("build");
            node.artifactHash = save(run, "build", Json.write(result));
            if (result.passed()) {
                node.state = Run.State.SUCCEEDED;
                audit(run, "runner", "build", "SUCCEEDED", "tests passed");
            } else if (run.repairs < REPAIRS) {
                run.repairs++;
                if (node.firstFailureAt == null) node.firstFailureAt = System.currentTimeMillis();
                // A test that does not compile goes back to the test writer; anything else to the developer.
                String owner = result.log().contains("COMPILATION ERROR") && result.log().contains("/src/test/")
                        ? "tests" : "code";
                run.nodes.get(owner).state = Run.State.PENDING;
                run.nodes.get(owner).feedback = result.log();
                node.state = Run.State.PENDING;
                audit(run, "runner", "build", "FAILED", "repair by '" + owner + "': " + result.log());
            } else {
                workspace.discard(run.id);
                node.state = Run.State.ROLLED_BACK;
                finish(run, Run.Status.ROLLED_BACK);
                audit(run, "runner", "build", "ROLLED_BACK", "still failing after repair: " + result.log());
            }
            drive(run);
        }
    }

    private String releaseReport(Run run) {
        var review = Json.object(artifact(run, "review"));
        for (var finding : review.get("findings")) {
            if ("blocker".equals(finding.path("severity").asText())) {
                throw new IllegalStateException("Release blocked: " + finding.path("detail").asText());
            }
        }
        return Json.write(Map.of("review", review, "files", changedFiles(run, "code", "tests", "docs").keySet()));
    }

    private void complete(Run run, String id, int revision, String output, String reason) {
        synchronized (run) {
            if (stale(run, id, revision)) return;
            var node = run.nodes.get(id);
            node.artifactHash = save(run, id, output);
            node.feedback = null;
            if (id.equals("requirements") && !Json.object(output).path("questions").isEmpty()) {
                node.state = Run.State.WAITING_INPUT;
                pause(run, Run.Status.WAITING_INPUT);
                audit(run, id, id, "WAITING_INPUT", "questions need answers");
            } else if (Graph.APPROVAL_NODES.contains(id)) {
                node.state = Run.State.WAITING_APPROVAL;
                pause(run, Run.Status.WAITING_APPROVAL);
                audit(run, id, id, "WAITING_APPROVAL", "plan hash " + planHash(run));
            } else {
                node.state = Run.State.SUCCEEDED;
                audit(run, id, id, "SUCCEEDED", reason);
                drive(run);
            }
        }
    }

    private void fail(Run run, String id, int revision, String reason) {
        synchronized (run) {
            if (stale(run, id, revision)) return;
            run.nodes.get(id).state = Run.State.FAILED;
            if (run.nodes.get(id).firstFailureAt == null) run.nodes.get(id).firstFailureAt = System.currentTimeMillis();
            pause(run, Run.Status.FAILED);
            audit(run, "engine", id, "FAILED", reason);
        }
    }

    /** Results from an older revision or a stopped run are never applied. */
    private boolean stale(Run run, String id, int revision) {
        if (run.revision == revision && run.status != Run.Status.CANCELLED) return false;
        audit(run, "engine", id, "IGNORED", "result from revision " + revision);
        return true;
    }

    public String planHash(Run run) {
        return Json.sha256(run.revision + ":" + run.nodes.get("architecture").artifactHash + ":"
                + run.nodes.get("impact").artifactHash + ":" + run.nodes.get("plan").artifactHash);
    }

    public Run decide(String runId, String nodeId, boolean approved, String reviewer, String reason,
                      int revision, String planHash) {
        var run = get(runId);
        synchronized (run) {
            var node = run.nodes.get(nodeId);
            if (run.status != Run.Status.WAITING_APPROVAL || node == null || node.state != Run.State.WAITING_APPROVAL) {
                throw new IllegalStateException("No approval is pending for " + nodeId);
            }
            if (reviewer == null || reviewer.isBlank() || graph.dependencies().containsKey(reviewer)) {
                throw new IllegalStateException("A named human reviewer is required");
            }
            if (revision != run.revision || !planHash(run).equals(planHash)) {
                throw new IllegalStateException("Stale approval: the plan has changed, review it again");
            }
            if (approved && nodeId.equals("release")
                    && !Json.sha256(Json.write(workspace.sources())).equals(run.baseHash)) {
                throw new IllegalStateException("The project changed since this run started; start a new run");
            }
            run.approvals.add(new Run.Approval(nodeId, reviewer, approved, reason, revision, planHash,
                    System.currentTimeMillis()));
            resume(run);
            if (!approved) {
                node.state = Run.State.CANCELLED;
                workspace.discard(run.id);
                finish(run, Run.Status.CANCELLED);
                audit(run, reviewer, nodeId, "REJECTED", reason);
                return run;
            }
            if (nodeId.equals("release")) {
                workspace.promote(changedFiles(run, "code", "tests", "docs"));
                node.state = Run.State.SUCCEEDED;
                finish(run, Run.Status.SUCCEEDED);
                audit(run, reviewer, nodeId, "SUCCEEDED", "approved and applied: " + reason);
                return run;
            }
            node.state = Run.State.SUCCEEDED;
            audit(run, reviewer, nodeId, "APPROVED", reason);
            drive(run);
            return run;
        }
    }

    public Run clarify(String runId, String answer) {
        var run = get(runId);
        synchronized (run) {
            if (run.status != Run.Status.WAITING_INPUT) throw new IllegalStateException("No question is pending");
            run.clarifications.add("Questions " + Json.object(artifact(run, "requirements")).path("questions")
                    + " Answer: " + answer);
            resume(run);
            replan(run, "clarification answered");
            return run;
        }
    }

    public Run change(String runId, String requirement) {
        var run = get(runId);
        synchronized (run) {
            if (run.status == Run.Status.SUCCEEDED || run.status == Run.Status.CANCELLED
                    || run.status == Run.Status.ROLLED_BACK) {
                throw new IllegalStateException("The run is finished");
            }
            resume(run);
            run.requirement = requirement;
            replan(run, "requirement changed: " + requirement);
            return run;
        }
    }

    /** New revision: every node is redone and earlier approvals no longer match the plan hash. */
    private void replan(Run run, String reason) {
        run.revision++;
        run.repairs = 0;
        run.status = Run.Status.RUNNING;
        run.nodes.forEach((id, node) -> {
            node.state = node.state == Run.State.PENDING ? Run.State.PENDING : Run.State.STALE;
            node.feedback = null;
        });
        audit(run, "user", null, "REPLAN", "revision " + run.revision + ", " + reason);
        drive(run);
    }

    /** Manual fallback after repeated failures: a human chooses to try again, live or from a recording. */
    public Run retry(String runId, String mode) {
        var run = get(runId);
        synchronized (run) {
            if (run.status != Run.Status.FAILED) throw new IllegalStateException("Nothing has failed");
            resume(run);
            if (MODES.contains(mode)) run.mode = mode;
            run.status = Run.Status.RUNNING;
            run.nodes.values().forEach(n -> {
                if (n.state == Run.State.FAILED) n.state = Run.State.PENDING;
            });
            audit(run, "user", null, "RETRY", "human retry, mode " + run.mode);
            drive(run);
            return run;
        }
    }

    public Run cancel(String runId) {
        var run = get(runId);
        synchronized (run) {
            if (run.status == Run.Status.SUCCEEDED || run.status == Run.Status.ROLLED_BACK) {
                throw new IllegalStateException("The run is finished");
            }
            resume(run);
            run.nodes.values().forEach(n -> {
                if (n.state == Run.State.RUNNING || n.state == Run.State.WAITING_APPROVAL
                        || n.state == Run.State.WAITING_INPUT) {
                    n.state = Run.State.CANCELLED;
                }
            });
            workspace.stop(run.id);
            finish(run, Run.Status.CANCELLED);
            audit(run, "user", null, "CANCELLED", "safe stop");
            return run;
        }
    }

    private void pause(Run run, Run.Status status) {
        run.status = status;
        run.waitingSince = System.currentTimeMillis();
    }

    private void resume(Run run) {
        if (run.waitingSince > 0) run.waitMillis += System.currentTimeMillis() - run.waitingSince;
        run.waitingSince = 0;
        if (run.status != Run.Status.CANCELLED) run.status = Run.Status.RUNNING;
    }

    private void finish(Run run, Run.Status status) {
        run.status = status;
        run.finishedAt = System.currentTimeMillis();
    }

    private void audit(Run run, String actor, String node, String to, String reason) {
        var event = new LinkedHashMap<String, Object>();
        event.put("runId", run.id);
        event.put("seq", ++run.eventSeq);
        event.put("at", System.currentTimeMillis());
        event.put("actor", actor);
        event.put("node", node);
        event.put("revision", run.revision);
        event.put("to", to);
        event.put("reason", reason == null ? "" : reason.substring(0, Math.min(reason.length(), 4000)));
        event.put("artifact", node == null ? null : run.nodes.get(node).artifactHash);
        event.put("previousHash", run.lastEventHash);
        run.lastEventHash = Json.sha256(Json.write(event));
        store.save(run, event);
    }

    private String save(Run run, String node, String content) {
        try {
            String hash = Json.sha256(content);
            Path dir = Files.createDirectories(runsDir.resolve(run.id).resolve("artifacts"));
            Files.writeString(dir.resolve(hash + ".json"), content);
            return hash;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String artifact(Run run, String node) {
        String hash = run.nodes.get(node).artifactHash;
        if (hash == null) return "{}";
        try {
            return Files.readString(runsDir.resolve(run.id).resolve("artifacts").resolve(hash + ".json"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Map<String, String> changedFiles(Run run, String... nodes) {
        var files = new TreeMap<String, String>();
        for (String node : nodes) {
            JsonNode out = Json.object(artifact(run, node));
            out.path("files").forEach(f -> files.put(f.path("path").asText(), f.path("content").asText()));
        }
        return files;
    }

    public List<Map<String, Object>> events(String runId) {
        return store.events(runId);
    }

    /** Computed from stored runs, never typed in. */
    public Map<String, Object> metrics() {
        var runs = store.all();
        var finished = runs.stream().filter(r -> r.status == Run.Status.SUCCEEDED || r.status == Run.Status.CANCELLED
                || r.status == Run.Status.ROLLED_BACK).toList();
        long started = 0, extra = 0, rolledBack = 0, unresolved = 0;
        var recoveries = new ArrayList<Long>();
        for (Run r : runs) {
            var events = store.events(r.id);
            extra += events.stream().filter(e -> "RETRY".equals(e.get("to")) && e.get("node") != null).count();
            extra += r.repairs;
            started += r.nodes.values().stream().filter(n -> n.attempts > 0).count();
            if (r.status == Run.Status.ROLLED_BACK) rolledBack++;
            for (var node : r.nodes.entrySet()) {
                Long failedAt = node.getValue().firstFailureAt;
                if (failedAt == null) continue;
                var recovered = events.stream().filter(e -> node.getKey().equals(e.get("node"))
                        && "SUCCEEDED".equals(e.get("to")) && ((Number) e.get("at")).longValue() >= failedAt).findFirst();
                if (recovered.isPresent()) recoveries.add(((Number) recovered.get().get("at")).longValue() - failedAt);
                else unresolved++;
            }
        }
        var m = new LinkedHashMap<String, Object>();
        m.put("runs", runs.size());
        m.put("finishedRuns", finished.size());
        m.put("successRate", finished.isEmpty() ? null
                : finished.stream().filter(r -> r.status == Run.Status.SUCCEEDED).count() / (double) finished.size());
        m.put("retriesPerStartedNode", started == 0 ? null : extra / (double) started);
        m.put("rollbackRate", finished.isEmpty() ? null : rolledBack / (double) finished.size());
        m.put("meanRecoveryMillis", recoveries.isEmpty() ? null
                : recoveries.stream().mapToLong(Long::longValue).average().orElse(0));
        m.put("recoveries", recoveries.size());
        m.put("unresolvedFailures", unresolved);
        m.put("meanDurationMillis", finished.isEmpty() ? null
                : finished.stream().mapToLong(r -> r.finishedAt - r.createdAt).average().orElse(0));
        m.put("meanActiveMillis", finished.isEmpty() ? null
                : finished.stream().mapToLong(r -> r.finishedAt - r.createdAt - r.waitMillis).average().orElse(0));
        return m;
    }
}

package dev.sravyav.orchestrator;

import java.security.MessageDigest;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class Api {
    public record NewRun(String requirement, String scenario, String mode, boolean injectFailure) {}
    public record Decision(String node, boolean approved, String reviewer, String reason, int revision, String planHash) {}
    public record Text(String text) {}

    private final Engine engine;
    private final byte[] token;

    Api(Engine engine, OrchestratorApplication.ReviewerToken token) {
        this.engine = engine;
        this.token = token.value().getBytes();
    }

    /** Every call that changes something needs the reviewer token. Agents never receive it. */
    private void authorize(String supplied) {
        if (supplied == null || !MessageDigest.isEqual(token, supplied.getBytes())) {
            throw new SecurityException("Missing or wrong reviewer token");
        }
    }

    @PostMapping("/runs")
    Map<String, Object> start(@RequestHeader(value = "X-Reviewer-Token", required = false) String key,
                              @RequestBody NewRun body) {
        authorize(key);
        return view(engine.start(body.requirement(), body.scenario(), body.mode(), body.injectFailure()));
    }

    @GetMapping("/runs/{id}")
    Map<String, Object> get(@PathVariable String id) {
        return view(engine.get(id));
    }

    @GetMapping("/runs/{id}/events")
    List<Map<String, Object>> events(@PathVariable String id) {
        return engine.events(id);
    }

    @GetMapping(value = "/runs/{id}/artifacts/{node}", produces = "application/json")
    String artifact(@PathVariable String id, @PathVariable String node) {
        var run = engine.get(id);
        if (!run.nodes.containsKey(node)) throw new NoSuchElementException("No such node");
        return engine.artifact(run, node);
    }

    @PostMapping("/runs/{id}/approve")
    Map<String, Object> approve(@RequestHeader(value = "X-Reviewer-Token", required = false) String key,
                                @PathVariable String id, @RequestBody Decision d) {
        authorize(key);
        return view(engine.decide(id, d.node(), d.approved(), d.reviewer(), d.reason(), d.revision(), d.planHash()));
    }

    @PostMapping("/runs/{id}/clarify")
    Map<String, Object> clarify(@RequestHeader(value = "X-Reviewer-Token", required = false) String key,
                                @PathVariable String id, @RequestBody Text body) {
        authorize(key);
        return view(engine.clarify(id, body.text()));
    }

    @PostMapping("/runs/{id}/replan")
    Map<String, Object> replan(@RequestHeader(value = "X-Reviewer-Token", required = false) String key,
                               @PathVariable String id, @RequestBody Text body) {
        authorize(key);
        return view(engine.change(id, body.text()));
    }

    @PostMapping("/runs/{id}/retry")
    Map<String, Object> retry(@RequestHeader(value = "X-Reviewer-Token", required = false) String key,
                              @PathVariable String id, @RequestBody Text body) {
        authorize(key);
        return view(engine.retry(id, body.text()));
    }

    @PostMapping("/runs/{id}/cancel")
    Map<String, Object> cancel(@RequestHeader(value = "X-Reviewer-Token", required = false) String key,
                               @PathVariable String id) {
        authorize(key);
        return view(engine.cancel(id));
    }

    @GetMapping("/metrics")
    Map<String, Object> metrics() {
        return engine.metrics();
    }

    private Map<String, Object> view(Run run) {
        synchronized (run) {
            var out = new LinkedHashMap<String, Object>();
            out.put("id", run.id);
            out.put("status", run.status);
            out.put("scenario", run.scenario);
            out.put("mode", run.mode);
            out.put("requirement", run.requirement);
            out.put("revision", run.revision);
            out.put("planHash", engine.planHash(run));
            var nodes = new ArrayList<Map<String, Object>>();
            run.nodes.forEach((id, n) -> nodes.add(Map.of("id", id, "state", n.state, "attempts", n.attempts,
                    "dependsOn", Graph.sdlc().dependencies().get(id))));
            out.put("nodes", nodes);
            out.put("approvals", List.copyOf(run.approvals));
            return out;
        }
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class, NoSuchElementException.class,
            SecurityException.class})
    ResponseEntity<Map<String, String>> error(Exception e) {
        var status = e instanceof SecurityException ? HttpStatus.UNAUTHORIZED
                : e instanceof NoSuchElementException ? HttpStatus.NOT_FOUND
                : e instanceof IllegalStateException ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(Map.of("error", String.valueOf(e.getMessage())));
    }
}

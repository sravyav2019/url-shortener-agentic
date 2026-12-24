package dev.sravyav.orchestrator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The explicit dependency graph. Order of work comes only from these edges. */
public record Graph(Map<String, List<String>> dependencies) {

    public static final Set<String> APPROVAL_NODES = Set.of("plan", "release");

    public static Graph sdlc() {
        var d = new LinkedHashMap<String, List<String>>();
        d.put("requirements", List.of());
        d.put("architecture", List.of("requirements"));
        d.put("impact", List.of("requirements"));
        d.put("plan", List.of("architecture", "impact"));
        d.put("code", List.of("plan"));
        d.put("tests", List.of("plan"));
        d.put("build", List.of("code", "tests"));
        d.put("docs", List.of("build"));
        d.put("review", List.of("build"));
        d.put("release", List.of("docs", "review"));
        return new Graph(d);
    }

    public Graph {
        validate(dependencies);
    }

    static void validate(Map<String, List<String>> dependencies) {
        var done = new HashSet<String>();
        var visiting = new HashSet<String>();
        for (String node : dependencies.keySet()) {
            visit(node, dependencies, visiting, done);
        }
    }

    private static void visit(String node, Map<String, List<String>> deps, Set<String> visiting, Set<String> done) {
        if (done.contains(node)) return;
        if (!deps.containsKey(node)) throw new IllegalArgumentException("Missing dependency: " + node);
        if (!visiting.add(node)) throw new IllegalArgumentException("Cycle at: " + node);
        for (String dependency : deps.get(node)) visit(dependency, deps, visiting, done);
        visiting.remove(node);
        done.add(node);
    }

    /** Nodes that can start now: not started, and every predecessor succeeded (the join rule). */
    public List<String> ready(Run run) {
        var ready = new ArrayList<String>();
        dependencies.forEach((id, deps) -> {
            var state = run.nodes.get(id).state;
            if ((state == Run.State.PENDING || state == Run.State.STALE)
                    && deps.stream().allMatch(d -> run.nodes.get(d).state == Run.State.SUCCEEDED)) {
                ready.add(id);
            }
        });
        return ready;
    }

    public Set<String> descendants(String start) {
        var found = new LinkedHashSet<String>();
        var grew = true;
        var from = new HashMap<String, Boolean>(Map.of(start, true));
        while (grew) {
            grew = false;
            for (var e : dependencies.entrySet()) {
                if (!from.containsKey(e.getKey()) && e.getValue().stream().anyMatch(from::containsKey)) {
                    from.put(e.getKey(), true);
                    found.add(e.getKey());
                    grew = true;
                }
            }
        }
        return found;
    }
}

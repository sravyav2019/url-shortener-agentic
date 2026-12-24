package dev.sravyav.orchestrator;

import java.util.List;
import java.util.Map;

public interface Store {
    /** Saves the run snapshot and its new audit event together. */
    void save(Run run, Map<String, Object> event);

    Run load(String id);

    List<Run> all();

    List<Map<String, Object>> events(String runId);
}

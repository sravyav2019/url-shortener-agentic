package dev.sravyav.orchestrator;

import java.util.Map;

/** The disposable copy of the target project where generated files are applied and tested. */
public interface Workspace {
    record Result(boolean passed, String log, String diff) {}

    Map<String, String> sources();

    Result build(String runId, Map<String, String> files);

    void discard(String runId);

    /** Kills a build that is in progress (safe stop). */
    default void stop(String runId) {}

    /** Copies only the approved files into the real project. */
    void promote(Map<String, String> files);
}

package dev.sravyav.orchestrator;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persisted state of one workflow run. Public fields keep the JSON mapping simple. */
public class Run {
    public enum Status { RUNNING, WAITING_INPUT, WAITING_APPROVAL, SUCCEEDED, FAILED, CANCELLED, ROLLED_BACK }

    public enum State { PENDING, RUNNING, WAITING_INPUT, WAITING_APPROVAL, SUCCEEDED, FAILED, STALE, CANCELLED, ROLLED_BACK }

    public static class Node {
        public State state = State.PENDING;
        public int attempts;
        public String artifactHash;
        public String feedback;
        public Long firstFailureAt;
    }

    public record Approval(String node, String reviewer, boolean approved, String reason, int revision,
                           String planHash, long at) {}

    public String id;
    public String scenario;
    public String mode;
    public String requirement;
    public boolean injectFailure;
    public int revision = 1;
    public Status status = Status.RUNNING;
    public String baseHash;
    public long createdAt;
    public long finishedAt;
    public long waitMillis;
    public long waitingSince;
    public int repairs;
    public List<String> clarifications = new ArrayList<>();
    public Map<String, Node> nodes = new LinkedHashMap<>();
    public List<Approval> approvals = new ArrayList<>();
    public long eventSeq;
    public String lastEventHash = "";
}

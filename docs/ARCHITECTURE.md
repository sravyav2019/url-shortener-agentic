# Architecture

Status: proposed, awaiting review. No code exists yet.

## 1. Goal

Two deliverables:

1. A URL shortener built as Java microservices on AWS.
2. An orchestrator that drives agents through the software lifecycle to build and change that service, with humans approving high-impact steps.

## 2. Components

| Module | Responsibility |
|---|---|
| `contracts` | Shared DTOs, event schema, OpenAPI definitions |
| `link-service` | Create, read, disable links (write path) |
| `redirect-service` | Resolve short code and redirect (read-heavy path) |
| `analytics-service` | Consume click events, serve statistics |
| `orchestrator` | Workflow engine, agents, gates, policies, audit log (CLI) |
| `infra` | AWS CDK in Java |

```
client ──> ALB ─┬─> link-service ──────> DynamoDB: links
                ├─> redirect-service ──> DynamoDB: links (read only)
                │         └── click event ──> SQS ──> DLQ
                └─> analytics-service <──────┘
                          └──> DynamoDB: click_stats, processed_events
```

## 3. Service design

Stack: Java 21, Spring Boot, Maven multi-module, AWS SDK for Java v2.

| API | Service |
|---|---|
| `POST /api/v1/links` | link |
| `GET /api/v1/links/{code}` | link |
| `DELETE /api/v1/links/{code}` | link |
| `GET /{code}` | redirect |
| `GET /api/v1/links/{code}/stats` | analytics |

| Table | Key | Notes |
|---|---|---|
| `links` | `code` | target URL, created time, status |
| `click_stats` | `code` + `day` | atomic counters |
| `processed_events` | `eventId` | duplicate protection, expires by TTL |

### Key decisions

| Decision | Reason | Cost |
|---|---|---|
| Random 7-character base62 code, conditional write, bounded retry on collision | Hard to guess, no central counter | Rare extra write |
| 302 redirect | Every click reaches us and is counted | More traffic than 301 |
| Click events sent asynchronously through SQS | Redirect stays fast if analytics is down | Stats lag; events can be lost on crash |
| Idempotent consumer | SQS can deliver twice | Extra table |
| In-process cache, short TTL | Fewer reads, no cache cluster | A disabled link may resolve until TTL ends |
| `redirect-service` reads the `links` table directly | Avoids a network hop on the hot path | Shared schema couples two services |

### Security and reliability

- Accept only `http` and `https`; reject private, loopback and self-referencing hosts.
- API key on management endpoints; rate limit on create.
- No raw client IP stored.
- One IAM role per service, least privilege.
- Timeouts, bounded retries, dead-letter queue, health and readiness checks.

## 4. AWS and local execution

| Concern | AWS | Local |
|---|---|---|
| Compute | ECS Fargate behind ALB | JVM processes or Docker Compose |
| Data | DynamoDB | DynamoDB Local |
| Queue | SQS with DLQ | ElasticMQ |
| Logs, metrics | CloudWatch | console, `/actuator` |
| Secrets | Secrets Manager | environment variables |

Everything runs locally with no AWS account. Deployment is optional, costs money while running (ALB and Fargate bill hourly), requires human approval, and has a matching destroy step.

Lambda was considered: cheaper when idle, but cold starts hurt redirect latency with Spring Boot.

## 5. Orchestrator

### Dependency graph

```
                    ┌─> implement ──┐
requirements ─> [A] ─> design ─> [A] ├─> tests ───────┼─> verify ─> release-readiness ─> [A]
                    └─> docs ───────┘
[A] = human approval
```

Tests are written from the design, in parallel with implementation. `verify` waits for all three branches (join).

Each node declares: dependencies, agent, entry gate, exit gate, maximum retries, fallback, rollback action, risk level. The graph is a YAML file.

### Node states

`PENDING → READY → RUNNING → SUCCEEDED`, plus `AWAITING_APPROVAL`, `FAILED`, `ROLLED_BACK`, `STALE`, `SKIPPED`.

### Behaviour

| Requirement | Design |
|---|---|
| Context and lineage | Append-only JSONL event log; artifacts stored by content hash; each decision records inputs, agent, rationale |
| Resume | State rebuilt from the event log |
| Gates | Real checks: schema validation, compile, tests, coverage, secret scan, API compatibility |
| Retry and fallback | Bounded retries with the failure fed back; then fallback; then escalate to a human |
| Rollback | Agents work in an isolated git worktree; discard or revert on failure |
| Safe stop | Stop command; limits on agent calls, tokens and wall time |
| Re-planning | A changed upstream hash marks descendants `STALE` and voids their approvals |
| Policy guardrails | Writable path allow-list, secret scan, dependency allow-list, approval for schema, API, IAM and deploy changes |
| Metrics | Success rate, retries, rollbacks, MTTR (failure to next success of that node), end-to-end latency with and without approval wait |

### Agents

One `Agent` interface, two implementations:

- **Scripted (default):** replays recorded outputs. Free and repeatable. Shows orchestration behaviour, not live generation.
- **LLM (optional):** Claude on Amazon Bedrock through the Anthropic Java SDK. Costs money. Output passes the same gates.

Failure injection flags force retries, rollback and safe stop during a demo.

### Why a custom engine

AWS Step Functions and Temporal are stronger in production. A small custom engine makes gates, re-planning and lineage visible to a reviewer and runs on a laptop. Trade-off: no distributed execution or high availability.

## 6. Limitations

- Single-machine orchestrator.
- Single AWS region.
- Simple API key instead of user accounts.
- Analytics are eventually consistent.

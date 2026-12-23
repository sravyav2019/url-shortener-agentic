# Architecture

Status: proposed, awaiting review. No code exists yet.

## 1. Goal

A URL shortener, plus an orchestrator that drives agents through the software lifecycle to change it, with humans approving high-impact steps.

Design rule: every component must be needed by the assignment or clearly justified.

## 2. Components

| Part | Technology | Runs |
|---|---|---|
| `shortener` | Java 21, Spring Boot | local, or AWS Lambda |
| `orchestrator` | Java 21, Spring Boot | local only |
| `ui` | Angular | served locally; link pages also bundled with `shortener` |
| Data | DynamoDB (DynamoDB Local on a laptop) | |

```
Browser (Angular)
  ├── Links page ─────> shortener ─────> DynamoDB
  └── Workflow page ──> orchestrator ──> event log and artifacts (local files)
                              └──> agents (scripted, or Claude on Amazon Bedrock)
```

The orchestrator stays local because it compiles and tests code, waits for human approval, and needs a disposable work copy.

## 3. Shortener

| API | Purpose |
|---|---|
| `POST /api/urls` | Create a short link |
| `GET /{code}` | 302 redirect and count the click |
| `GET /api/urls/{code}/analytics` | Total and daily clicks |
| `DELETE /api/urls/{code}` | Disable a link |

| Table | Key | Content |
|---|---|---|
| `links` | `code` | target URL, status, created time |
| `clicks` | `code` + `day` | counter |

- Random 7-character base62 code, saved only if unused, bounded retry.
- Clicks counted with an atomic increment during the redirect. If counting fails, the redirect still succeeds and the failure is logged.
- Accept only `http` and `https`; reject private, loopback and self-referencing hosts.
- API key on create and delete. No client IP stored.

## 4. AWS

One Lambda function with a function URL, two DynamoDB tables, CloudWatch logs. Defined with AWS CDK in Java. SnapStart reduces Java cold starts.

No servers, load balancer or cluster to run. Cost at demo volume should be very small; check current pricing before deploying. Deployment is optional and needs human approval.

## 5. What was left out

| Left out | Reason | Add when |
|---|---|---|
| Fargate, load balancer | Lambda runs one small app with less setup | steady high traffic |
| Three microservices | Nothing needs to scale or deploy separately yet | teams or load diverge |
| SQS | A counter increment is cheap enough to do inline | redirect latency or lost counts matter |
| Cache (Redis) | DynamoDB key lookup is fast enough | measured hot keys |

Trade-off: counting inline adds a database write to every redirect.

## 6. Orchestrator

```
requirement analysis ──unclear──> ask human ──> analyze again
        │ clear
   [approval] ─> design ─> [approval]
                    ├─> implement ─┐
                    ├─> tests ─────┼─> verify ─> release check ─> [approval]
                    └─> docs ──────┘
```

| Requirement | Design |
|---|---|
| Dependency graph and gates | YAML graph; each node has dependencies, entry gate, exit gate |
| Parallel and join | Implement, tests, docs run together; verify waits for all |
| Context and lineage | Append-only event log; artifacts stored by content hash |
| Approvals | Reviewer name and comment recorded; rejection stops the run |
| Retry and fallback | Up to 3 retries with the failure fed back, then fallback, then ask a human |
| Rollback | Work happens in a separate git worktree, discarded on failure |
| Safe stop | Stop button; limits on agent calls and time |
| Re-planning | Changed input marks downstream steps stale and voids their approvals |
| Guardrails | Writable path allow-list, secret scan, allow-listed build commands only |
| Real validation | Generated code is applied to the work copy, compiled and tested |
| Metrics | Success rate, retries, rollbacks, recovery time, end-to-end latency |

Node states: `PENDING`, `RUNNING`, `AWAITING_APPROVAL`, `SUCCEEDED`, `FAILED`, `ROLLED_BACK`, `STALE`.

Agents sit behind one interface. Scripted mode (default) replays recorded output and shows orchestration, not live generation. LLM mode uses Claude on Amazon Bedrock and costs money. Both pass the same gates.

The engine is custom and small so that gates and re-planning are visible. AWS Step Functions would be the production candidate.

## 7. Limitations

- Orchestrator runs on one machine.
- Reviewer names are not authenticated.
- API key instead of user accounts.
- The event log is append-only by convention, not tamper-proof.

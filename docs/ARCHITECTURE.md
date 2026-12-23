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
- Reliability: health check, request timeouts, input limits, rate limit on create, capped Lambda concurrency.
- API described in OpenAPI; table schema kept in the repo.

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
requirements ──unclear──> ask human ──> analyze again
     │ clear
[approval] ─> impact analysis ─> design + task plan ─> [approval]
                    ├─> implement ─┐
                    ├─> tests ─────┼─> verify ─> release readiness ─> [approval] ─> merge
                    └─> docs ──────┘
```

### Steps and gates

| Step | Entry gate | Exit gate |
|---|---|---|
| Requirements | request present | problem statement, acceptance criteria, assumptions; no open questions |
| Impact analysis | requirements approved | affected modules, APIs, tables and data flows listed from the real code |
| Design and task plan | impact report | design, API/schema changes, task graph with no cycles |
| Implement, tests, docs | design approved | compiles; tests exist per acceptance criterion; docs updated |
| Verify | all three done | tests pass, policies pass |
| Release readiness | verify passed | rollback note, risk list, run summary |

The task plan is produced per requirement: its tasks become sub-nodes, with their own dependencies, under implement, tests and docs. Impact analysis reads the source tree (packages, controllers, table access, imports).

### Control and recovery

| Need | Design |
|---|---|
| Context and decision lineage | Each decision records inputs, choice, reason, agent or person |
| Audit | Append-only event log, each entry chained to the previous hash, so edits are detectable |
| Retry | At most 3, with the failure fed back |
| Fallback | Second strategy (smaller task scope or other model), then hand to a human |
| Rollback | Discard the git worktree; after merge, revert the commit |
| Safe stop | Stop button; limits on agent calls, tokens and time; state kept for resume |
| Re-planning | Changed input marks downstream steps stale and voids their approvals |
| Metrics | Success rate, retries, rollbacks, mean time to recovery, latency with and without approval wait |

Node states: `PENDING`, `RUNNING`, `AWAITING_APPROVAL`, `SUCCEEDED`, `FAILED`, `ROLLED_BACK`, `STALE`.

### Policy guardrails

| Area | Rule |
|---|---|
| Security | secret scan; writable path allow-list; only listed build commands |
| Compliance | dependency and licence allow-list; no personal data in logs or tables |
| Change control | API, schema, dependency, IAM or deploy changes need approval; limit on change size |

### Autonomy boundaries

| Agents may, alone | Need human approval | Never |
|---|---|---|
| read code, edit the work copy, compile, test | requirements, design, merge, deploy | push, read secrets, change the policies or gates |

### Agents

One interface, two modes. LLM mode (Claude on Amazon Bedrock, Anthropic Java SDK, default model `global.anthropic.claude-opus-5-6`, configurable) is the real agentic path and costs money. Replay mode reruns recorded LLM output so reviewers need no account. Both pass the same gates.

The engine is custom and small so that gates and re-planning are visible. AWS Step Functions would be the production candidate.

## 7. Risks and failure scenarios

| Risk | Guardrail |
|---|---|
| Agent writes wrong code that looks right | compile, tests, human approval |
| Agent writes weak tests to pass | tests tied to acceptance criteria, reviewed at approval |
| Instructions hidden in a requirement | agent output is data; fixed commands and path allow-list |
| Endless retries or cost | retry, call, token and time limits |
| Process dies mid-run | resume from event log |
| Malicious link target | URL checks, disable endpoint |
| DynamoDB unavailable | redirect returns an error; health check reports it |

## 8. Limitations

- Orchestrator runs on one machine.
- Reviewer names are not authenticated.
- API key instead of user accounts.
- Hash chaining detects log edits but does not prevent them.
- Secret scan and policy checks are not a full security analysis.

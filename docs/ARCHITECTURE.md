# Architecture

Status: orchestrator and dashboard built. The agents built the shortener in `target/` in run `111f66dd` using Claude Opus 5.6. Runs with the local 7b model rolled back at the build gate. Runs `cdf80cf6` and `79a2d99b` added link expiry and a way to change it (brownfield). Run `4d6320d4` added deletion after asking a question (ambiguous). See [SUMMARY.md](SUMMARY.md).

## 1. Goal

Turn a requirement into a tested, approved, reviewable code change. The orchestrator is the main deliverable; the URL shortener is the product it builds and changes.

## 2. Components

| Folder | What it is |
|---|---|
| `orchestrator/` | Spring Boot: dependency graph, agents, gates, policies, approvals, run API, isolated runner |
| `target/` | Separate Spring Boot URL shortener. Started as an empty skeleton; agents built the features |
| `web/` | Angular dashboard |
| `scenarios/` | Scenario inputs, recorded model replies, fault fixtures |
| `docs/` | Design, setup, summary |

```
Angular ──> orchestrator ──> Claude (Bedrock or Claude Code login), Ollama, or recorded replies
                 │──> AWS DynamoDB: runs and audit events
                 │──> artifact files (hashed)
                 └──> macOS sandbox ──> throw-away copy of target/
target (URL shortener) ──> AWS DynamoDB (tests: DynamoDB Local :8000)
```

AWS services used: Bedrock and DynamoDB. Sandboxed tests of generated code use DynamoDB Local, with no AWS keys.

## 3. Shortener

| API | Purpose |
|---|---|
| `POST /api/links` | Create a short link (201) |
| `GET /r/{code}` | 302 redirect with `no-store`; 404 missing; 410 expired (added by brownfield run `cdf80cf6`) |
| `GET /api/links/{code}/analytics` | Click count |
| `PATCH /api/links/{code}` | Set or replace the expiry (added by brownfield run `79a2d99b`) |
| `DELETE /api/links/{code}` | Permanently delete a link (added by run `4d6320d4`) |
| `GET /actuator/health` | Health |

- Random base62 code, unique insert, bounded collision retries.
- Atomic click increment. If counting fails, still redirect and record the failure.
- Reliability: health check, request timeouts, input size limit, rate limit on create.
- Accept only `http` and `https`. No full URLs or personal data in logs.

## 4. Workflow graph

```
requirements ──unclear──> ask human ──> new revision
      │
      ├─> architecture ──────┐
      └─> codebase impact ───┴─> plan ─> [APPROVAL 1]
                                           ├─> code ───┐
                                           └─> tests ──┴─> apply, build, test
                                                             ├─> documentation ──┐
                                                             └─> review ─────────┴─> release readiness
                                                                                        ─> [APPROVAL 2] ─> summary
```

- Nodes, typed edges and a revision number; acyclicity is checked.
- Two workers. A join needs every predecessor to pass at the current revision.
- Entry gate: requirement revision and base commit are valid. Exit gate: expected artifact exists and policy passes.
- States: `PENDING`, `RUNNING`, `WAITING_INPUT`, `WAITING_APPROVAL`, `SUCCEEDED`, `FAILED`, `STALE`, `CANCELLED`, `ROLLED_BACK`.
- State and audit event are saved in one transaction, so runs resume after restart.

## 5. Agents

| Agent | Produces | Checked by |
|---|---|---|
| Requirements | criteria, assumptions, questions | no open questions |
| Architecture and impact | design, affected files, APIs, data flows | files exist |
| Planner | task graph with dependencies and risk | no cycles, approval 1 |
| Coder | edits under `src/main` | build |
| Test writer | edits under `src/test`, from the agreed API, not the coder's output | tests run |
| Reviewer and documenter | findings, README and API docs | approval 2 |

Agents return schema-checked JSON. They never run commands. Build and test are plain Java, so no model grades its own work.

Model access: Anthropic Java SDK on Bedrock, default `global.anthropic.claude-opus-5-6`, using the `bedrock-dev` profile. `claude` mode runs the `claude` command with the user's own login, no tools and no API keys in its environment; it is for personal use on one machine. Local mode uses the open-weight `qwen2.5-coder:7b` through Ollama, with no cloud call; there the developer agent writes one file per call. Replay mode reruns recorded replies and is labelled as such.

## 6. Control and recovery

| Need | Design |
|---|---|
| Approval | Reviewer token checked on the server; records reviewer, decision, reason, revision and plan hash; old approvals rejected; agents cannot approve |
| Retry | Transient model errors: 3 attempts with backoff; rejected requests are not retried. Failed build: up to 3 repair attempts; files not sent again are kept, and an agent may answer that its files are not the cause; in local mode only the files the build log names are rewritten |
| Fallback | Pause for manual input, or replay mode chosen explicitly |
| Rollback | Reset the disposable worktree to its approved base and keep the evidence |
| Safe stop | Cancel stops scheduling and kills build processes |
| Re-planning | New requirement revision marks later nodes and approvals stale; late results from old revisions are ignored |
| Lineage and audit | Every artifact hashed with producer, inputs, revision and commit; every transition logged with actor and reason |

## 7. Guardrails

| Area | Rule |
|---|---|
| Running generated code | `sandbox-exec`: localhost only, no orchestrator ports, no home directory or AWS credentials, empty environment, 5 minute limit, offline Maven. Mockito is loaded as a Java agent because the sandbox blocks self-attach |
| Files | Only `src/main` and `src/test` inside the worktree; size and type limits |
| Change control | No build file, dependency, IAM or deployment changes by agents |
| Security and compliance | Secret and unsafe-change scan; report if no dependency scan is available; no personal data sent or logged |
| AWS account | `bedrock-dev` can only call the models; deactivate root keys before live runs |

The skeleton `pom.xml` must list every dependency, because agents cannot edit it.

## 8. Metrics

Success rate, retries per node, rollbacks per run, mean time from failure to recovery (with unresolved count), latency with and without approval wait. Show sample sizes; separate live from replay.

## 9. Risks and limitations

| Risk | Guardrail |
|---|---|
| Plausible but wrong code | build, tests, human approval |
| Weak tests | tests written from criteria, reviewed |
| Architecture and impact run in parallel and may name different classes | plan approval; the developer sees both. Running impact after architecture would remove the mismatch |
| Instructions hidden in input | fixed commands, path limits |
| Runaway cost | attempt and time limits |

Limitations: one machine and one process; local files for artifacts; apps run with the account root profile; demo reviewer token; audit log is not tamper-proof; the sandbox is not hardened; DynamoDB Local listens on all interfaces; no production deployment.

## 10. Path to production (suggested, not built)

| Prototype | Production suggestion | Why |
|---|---|---|
| DynamoDB with root profile | DynamoDB with a least-privilege role | limit damage from bugs |
| DynamoDB workflow state, one writer | DynamoDB with version checks | several orchestrator instances |
| Local artifact files | S3 with versioning and retention | durable, protected evidence |
| Count during redirect | SQS and a consumer with duplicate protection | redirect unaffected by analytics |
| Run on a laptop | Lambda or ECS Fargate, defined with CDK | availability |
| In-process rate limit | API Gateway or WAF | limit shared by all instances |
| Local logs and metrics | CloudWatch with alarms | monitoring |
| Reviewer token | Cognito or company single sign-on with roles | real identity |
| Container runner | isolated build service, one-time environments | stronger sandbox |
| Custom engine | consider Step Functions or Temporal | durable execution |

Code reaches storage and the model through interfaces, so these can be swapped without changing business logic.

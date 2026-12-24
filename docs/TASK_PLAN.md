# Original task plan

Written before the build and kept as a record. What changed: Bedrock was blocked, so the runs used Claude through Claude Code; the ambiguous scenario became "Let users delete their links."; and failure recovery was shown by a real failed build, not an injected one. Results are in [SUMMARY.md](SUMMARY.md).

About 16 hours of building, plus a day to study and rehearse. Each step ends with a runnable check.

| When | Task | Done when |
|---|---|---|
| Setup | Install JDK 21, Maven, DynamoDB Local | versions print |
| Day 1, 0-1h | Skeletons for orchestrator, target, web | both Java apps compile |
| Day 1, 1-4h | Graph, scheduler, gates, approvals, event log | parallel, join and pause/resume tests pass |
| Day 1, 4-6h | Bedrock adapter, JSON contracts, isolated runner | a generated edit is applied and tested; build cannot read AWS keys |
| Day 1, 6-8h | Greenfield run | create, redirect, analytics work |
| Day 2, 0-2h | Brownfield run: link expiry with injected failure | legacy and expiry tests pass; failure evidence kept |
| Day 2, 2-3h | Ambiguous run: clarify, change, re-plan | old approval rejected, new one given |
| Day 2, 3-5h | Angular dashboard and metrics | runs driven from the browser |
| Day 2, 5-8h | Fixes, README, summary, rehearsal | a fresh clone runs |

## Scenarios

| Type | Requirement | Shows |
|---|---|---|
| Greenfield | Build create, redirect and click count from the skeleton | parallel work, join, approvals |
| Brownfield | Add optional expiry; 410 when expired; old links unchanged | impact analysis, retry, rollback |
| Ambiguous | "Make links expire automatically" | questions, 30 days changed to 7, re-planning |

## Tests

Scheduler fork and join, cycles, denied and stale approvals, retry limit, rollback, cancel, restart, URL validation, redirect, clicks, expiry. All three scenarios run against the real target build.

## If behind

Drop UI detail first (use REST calls). Never drop: live Bedrock run, approvals, real tests, three scenarios, final summary.

## 10-minute demo

| Minutes | Show |
|---|---|
| 0-2 | Architecture and graph |
| 2-5 | Greenfield |
| 5-7 | Brownfield failure and recovery |
| 7-9 | Ambiguous input and re-planning |
| 9-10 | Audit, metrics, limitations |

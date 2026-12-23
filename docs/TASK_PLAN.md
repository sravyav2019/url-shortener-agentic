# Task plan

Order follows dependencies. Each task ends with a runnable check and its own commit.

## Day 1: foundation and core service

| ID | Task | Needs | Done when |
|---|---|---|---|
| T0 | Install JDK 21, Maven, Docker | - | versions print |
| T1 | Maven multi-module skeleton, CI | T0 | `mvn verify` passes |
| T2 | Contracts and OpenAPI | T1 | spec validates |
| T3 | `link-service` | T2 | unit and integration tests pass |
| T4 | `redirect-service` | T3 | create then redirect works locally |

## Day 2: orchestrator

| ID | Task | Needs | Done when |
|---|---|---|---|
| T5 | Graph model, scheduler, parallel and join | T1 | ordering tests pass |
| T6 | Event log, artifacts, resume | T5 | killed run resumes |
| T7 | Gates, policies, approvals | T6 | blocked action stays blocked |
| T8 | Retry, fallback, rollback, safe stop | T7 | failure injection tests pass |
| T9 | Re-planning and metrics | T8 | design change reruns only descendants |
| T10 | Scripted agent, then Bedrock agent | T7 | scripted run completes end to end |

## Day 3: analytics, scenarios, delivery

| ID | Task | Needs | Done when |
|---|---|---|---|
| T11 | `analytics-service` with SQS | T4 | duplicate events counted once |
| T12 | Greenfield scenario | T4, T10 | run report produced |
| T13 | Brownfield scenario: add link expiry | T12 | impact analysis lists affected modules and APIs |
| T14 | Ambiguous scenario: "make links safer" | T12 | questions and assumptions recorded before design |
| T15 | CDK stack | T11 | `cdk synth` passes |
| T16 | Setup, testing approach, engineering summary | all | a fresh clone runs from the README |

## Testing

- Unit: code generation, URL validation, graph scheduling, state transitions.
- Integration: services against DynamoDB Local and ElasticMQ.
- End to end: create, redirect, stats.
- Orchestrator: injected failures for each recovery path.

## If time runs short, cut in this order

1. Real AWS deployment (keep `cdk synth`).
2. Bedrock agent (keep scripted).
3. In-process cache and rate limiting.

Never cut: orchestrator governance, the three scenarios, tests.

## Risks

| Risk | Mitigation |
|---|---|
| Orchestrator takes longer than a day | Build T5 to T8 first; keep the graph small |
| Scripted agents look staged | Record outputs from real runs; state the limitation |
| AWS cost | Local by default; destroy after any demo |

# Task plan

Each task ends with a runnable check and its own commit.

## Day 1: shortener

| ID | Task | Needs | Done when |
|---|---|---|---|
| T0 | Install JDK 21, Maven, DynamoDB Local | - | versions print |
| T1 | Maven skeleton (`shortener`, `orchestrator`), CI | T0 | `mvn verify` passes |
| T2 | Create, redirect, analytics, disable | T1 | unit and integration tests pass |
| T3 | Angular links page | T2 | create and view clicks in the browser |

## Day 2: orchestrator

| ID | Task | Needs | Done when |
|---|---|---|---|
| T4 | Graph, parallel, join, event log | T1 | ordering and resume tests pass |
| T5 | Gates, policies, approvals, clarification loop, impact analysis, task plan | T4 | rejected approval stops the run |
| T6 | Retry, rollback, safe stop, re-planning | T5 | injected failures recover or stop |
| T7 | Work copy with real compile and test | T6 | bad code fails the gate |
| T8 | Scripted agents, metrics | T7 | one run completes end to end |

## Day 3: scenarios and delivery

| ID | Task | Needs | Done when |
|---|---|---|---|
| T9 | Angular workflow page: graph state, approve, reject, metrics | T8 | a run is driven from the browser |
| T10 | Greenfield, brownfield (link expiry), ambiguous ("make links safer") | T8 | three run reports |
| T11 | Bedrock agent; record its output for replay | T8 | each scenario has one live run |
| T12 | CDK deploy to Lambda (optional) | T3 | `cdk synth` passes |
| T13 | Setup, testing approach, summary, demo script | all | a fresh clone runs from the README |

## Cut order if short of time

1. AWS deployment (keep `cdk synth`).
2. Workflow page (use REST calls).
3. Links page.

Never cut: governance, live LLM run, three scenarios, tests, final summary.

T11 is done before T10 so scenarios record real output.

## 10-minute demo

| Minutes | Show |
|---|---|
| 0-2 | Architecture and shortener |
| 2-5 | Greenfield run with approval, injected failure, recovery |
| 5-7 | Brownfield impact analysis, ambiguous clarification |
| 7-9 | Parallel join, audit log, metrics |
| 9-10 | Test evidence and limitations |

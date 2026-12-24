# Architecture

The goal is to turn a requirement into a tested, approved, reviewable code change. The orchestrator is the main deliverable; the URL shortener is the product it builds and changes. Results of the real runs are in [SUMMARY.md](SUMMARY.md).

**Contents:** [1 System](#1-system) · [2 Orchestrator](#2-inside-the-orchestrator) · [3 Workflow](#3-workflow) · [4 One run](#4-one-run-step-by-step) · [5 States](#5-run-states) · [6 Build and repair](#6-build-and-repair) · [7 Agents](#7-agents) · [8 Security](#8-security) · [9 Data](#9-data) · [10 Shortener](#10-url-shortener) · [11 Decisions](#11-decisions-and-trade-offs) · [12 Limits](#12-limits) · [13 Production](#13-path-to-production)

## 1. System

```mermaid
flowchart LR
    person(["Person"])
    subgraph mac["Developer's Mac"]
        web["Dashboard<br/>Angular :4200"]
        orc["Orchestrator<br/>Spring Boot :8080"]
        files[("runs/<br/>artifacts and logs")]
        sandbox["Sandbox<br/>copy of target/"]
        ddblocal[("DynamoDB Local<br/>:8000")]
        target["URL shortener<br/>target/ :8081"]
        ollama["Ollama :11434"]
    end
    subgraph models["Claude"]
        cli["Claude Code login"]
        bedrock["Amazon Bedrock"]
    end
    subgraph aws["AWS DynamoDB, us-west-2"]
        orctables[("orchestrator_runs<br/>orchestrator_events")]
        links[("shortener-links")]
    end
    person --> web -->|"REST"| orc
    orc -->|"claude mode"| cli
    orc -->|"live mode"| bedrock
    orc -->|"local mode"| ollama
    orc --> files
    orc --> orctables
    orc -->|"mvn test"| sandbox --> ddblocal
    orc ==>|"after release approval"| target --> links
```

| Part | Role |
|---|---|
| `web/` | Shows runs, evidence and questions; sends decisions |
| `orchestrator/` | Runs the workflow, calls models, applies checks, records everything |
| `target/` | The URL shortener. It started as an empty skeleton |
| AWS DynamoDB | Run state, audit events and short links |
| DynamoDB Local | Used only by tests of generated code, which get no AWS keys |

The orchestrator and the shortener are separate applications. The shortener does not need the orchestrator to run.

## 2. Inside the orchestrator

```mermaid
flowchart TB
    api["Api<br/>REST and reviewer token"]
    engine["Engine<br/>scheduling, retries, approvals, audit"]
    graphc["Graph<br/>dependencies, cycle check"]
    agents["Agents<br/>prompts and reply checks"]
    models["Models<br/>live, claude, local, replay"]
    ws["Workspace<br/>SandboxWorkspace"]
    store["Store<br/>DynamoStore"]
    api --> engine
    engine --> graphc
    engine --> agents
    engine --> models
    engine --> ws
    engine --> store
    models --> ext1["Claude or Ollama"]
    ws --> ext2["sandbox-exec and Maven"]
    store --> ext3[("AWS DynamoDB")]
```

`Models`, `Workspace` and `Store` are interfaces, so a provider can be replaced without changing the engine. The engine tests use fakes for them.

State changes happen under a lock for each run and are saved with an audit event. Slow work, meaning model calls and builds, happens outside the lock on two worker threads.

## 3. Workflow

```mermaid
flowchart TD
    req["requirements"] -->|"questions"| ask{{"Person answers"}}
    ask -->|"revision + 1"| req
    req --> arch["architecture"]
    req --> impact["impact"]
    arch --> plan["plan"]
    impact --> plan
    plan --> a1{{"Approval 1"}}
    a1 -->|"approve"| code["code"]
    a1 -->|"approve"| tests["tests"]
    a1 -->|"reject"| stop1["CANCELLED"]
    code --> build["build<br/>apply, compile, test"]
    tests --> build
    build --> docs["docs"]
    build --> review["review"]
    docs --> release["release<br/>no blocker findings"]
    review --> release
    release --> a2{{"Approval 2"}}
    a2 -->|"reject"| stop2["CANCELLED"]
    a2 -->|"approve"| done["Files written to target/<br/>SUCCEEDED"]
```

- The order comes only from the dependency graph in `Graph.java`. No model decides what happens next.
- A step starts when everything it depends on has succeeded. At most two steps run at once.
- Every step has an exit gate: its reply must have the expected fields and pass the file rules.

## 4. One run, step by step

```mermaid
sequenceDiagram
    actor P as Person
    participant D as Dashboard
    participant E as Orchestrator
    participant M as Claude
    participant S as Sandbox
    participant DB as DynamoDB
    P->>D: Requirement and token
    D->>E: POST /api/runs
    E->>DB: Save run and event
    E->>M: requirements
    alt Requirement is unclear
        M-->>E: Questions
        E-->>P: WAITING_INPUT
        P->>E: Answers (revision 2)
        E->>M: requirements, with the answers
    end
    M-->>E: Criteria and assumptions
    par
        E->>M: architecture
    and
        E->>M: impact
    end
    E->>M: plan
    E-->>P: WAITING_APPROVAL with evidence and plan hash
    P->>E: Approve plan
    par
        E->>M: code
    and
        E->>M: tests, without seeing the code
    end
    E->>S: Apply files, compile, run all tests
    S-->>E: Result, log and diff
    par
        E->>M: docs
    and
        E->>M: review
    end
    E-->>P: WAITING_APPROVAL with build and review
    P->>E: Approve release
    E->>E: Check target/ is unchanged, write files
    E->>DB: SUCCEEDED
```

Every step also saves the run and an audit event; the diagram shows only the first and last.

## 5. Run states

```mermaid
stateDiagram-v2
    [*] --> RUNNING
    RUNNING --> WAITING_INPUT: agent has questions
    WAITING_INPUT --> RUNNING: answers, new revision
    RUNNING --> WAITING_APPROVAL: plan or release ready
    WAITING_APPROVAL --> RUNNING: plan approved
    WAITING_APPROVAL --> SUCCEEDED: release approved
    WAITING_APPROVAL --> CANCELLED: rejected
    RUNNING --> FAILED: step failed after retries
    FAILED --> RUNNING: person clicks Retry
    RUNNING --> ROLLED_BACK: build still failing after 3 repairs
    RUNNING --> CANCELLED: person cancels
    SUCCEEDED --> [*]
    ROLLED_BACK --> [*]
    CANCELLED --> [*]
```

A paused or failed run can also be cancelled, or given a changed requirement. A new requirement or answer starts a new revision: every step is redone, and approvals and late results from the old revision no longer count.

After a restart, steps that were in progress are queued again.

## 6. Build and repair

```mermaid
flowchart TD
    start["Generated code and tests"] --> copy["Copy target/ to runs/ID/work<br/>and commit it as the base"]
    copy --> apply["Apply generated files, record the diff"]
    apply --> run["mvn test in the sandbox<br/>offline, 5 minute limit"]
    run --> ok{"All tests pass?"}
    ok -->|"yes"| next["docs and review"]
    ok -->|"no"| left{"Fewer than 3 repairs?"}
    left -->|"no"| rb["Delete the copy, keep log and artifacts<br/>ROLLED_BACK"]
    left -->|"yes"| who{"Tests do not compile?"}
    who -->|"yes"| t["Test writer gets the log"]
    who -->|"no"| c["Developer gets the log"]
    t --> apply2["Merge changed files with the earlier ones"]
    c --> apply2
    apply2 --> copy
```

| Problem | Response |
|---|---|
| Temporary model error, or a reply that fails its gate | Up to 3 attempts, with a growing wait |
| Request rejected by the model provider | No retry |
| Build or test failure | Up to 3 repairs, then roll back |
| The agent says its files are not the cause | Recorded, and the build decides again |
| Blocker finding in the review | The release step fails |
| `target/` changed while the run was active | Release approval is refused |

`target/` is never touched before release approval, so a rollback only deletes the copy.

## 7. Agents

| Agent | Produces | May write | Checked by |
|---|---|---|---|
| Requirements | Criteria, assumptions, questions | Nothing | No open questions |
| Architecture | Design, API contract, schema | Nothing | Required fields, approval 1 |
| Impact | Affected files, APIs, data flows, risks | Nothing | Files to modify exist, approval 1 |
| Planner | Tasks, dependencies, risk, validation | Nothing | No cycles, approval 1 |
| Developer | Code | `src/main/` | Build |
| Test writer | Tests | `src/test/` | Build |
| Reviewer | Findings and rollback steps | Nothing | Blockers stop the release, approval 2 |
| Documenter | README | `README.md` | Approval 2 |

- Agents only return JSON. They have no tools and cannot run commands, and none can approve its own work.
- The test writer sees the requirements, design and existing tests, but not the new code, so tests check the contract and not the implementation.

| Mode | Model access |
|---|---|
| `claude` | The `claude` command with the user's own login. No tools, and API keys are removed from its environment. Personal use on one machine only |
| `live` | Anthropic Java SDK on Amazon Bedrock. Built but not proven, because access is blocked on the author's account |
| `local` | `qwen2.5-coder:7b` through Ollama. The developer agent writes one file per call |
| `replay` | Repeats replies recorded by an earlier run on the same machine |

## 8. Security

```mermaid
flowchart LR
    subgraph trusted["Trusted"]
        person(["Person with the token"])
        orc["Orchestrator<br/>holds AWS profile and token"]
        target["target/"]
    end
    subgraph untrusted["Not trusted"]
        model["Model replies"]
        subgraph sb["Sandbox: no internet, keys or home directory"]
            gen["Generated code and tests"]
        end
    end
    person -->|"X-Reviewer-Token"| orc
    model -->|"JSON"| gate{"Reply checks<br/>paths, size, content"}
    gate --> orc
    orc --> gen
    gen -->|"test result"| orc
    orc ==>|"approval 2"| target
```

| Area | Rule |
|---|---|
| Changing calls | Need the reviewer token, which is generated on first start, git-ignored and never given to an agent |
| Approvals | Tied to the revision and to a hash of the design, impact and plan. A stale approval is refused |
| File paths | Only the folder each agent may write to. No `..`, links, or build files |
| File content | At most 30 files of 60,000 characters each. Refused if it contains an AWS key, a private key or code that starts processes |
| Sandbox network | Localhost only, and not the orchestrator or Ollama ports |
| Sandbox files | No access to the home directory except the copy and read access to the Maven cache |
| Sandbox environment | Emptied, so no AWS variables or tokens |
| Network exposure | The orchestrator listens on `127.0.0.1` only |

This limits damage from wrong or hostile generated code, but `sandbox-exec` is not a hardened sandbox. The content check looks for a few patterns and is not a full secret or dependency scan.

## 9. Data

```mermaid
erDiagram
    ORCHESTRATOR_RUNS ||--|{ ORCHESTRATOR_EVENTS : "has"
    ORCHESTRATOR_RUNS {
        string id PK "8 characters"
        string body "JSON: status, revision, steps, approvals"
    }
    ORCHESTRATOR_EVENTS {
        string runId PK "partition key"
        number seq PK "sort key: 1, 2, 3"
        string body "JSON: actor, step, reason, hashes"
    }
    SHORTENER_LINKS {
        string code PK "7 base62 characters"
        string url "destination"
        number clicks "starts at 0"
        number expiresAt "epoch seconds, optional"
    }
```

- A run and its new event are written in one DynamoDB transaction, so state and history cannot disagree.
- An event can only be added, never replaced, by the application. Each one holds the hash of the one before:

```mermaid
flowchart LR
    e1["event 1<br/>CREATED"] -->|"hash"| e2["event 2<br/>RUNNING"] -->|"hash"| e3["event 3<br/>SUCCEEDED"]
    e3 -.->|"artifact hash"| a[("runs/ID/artifacts/<br/>HASH.json")]
```

- Step outputs are local files named by their SHA-256 hash, which the events refer to.

Metrics at `GET /api/metrics` are calculated from these records: success rate, retries, rollback rate, recovery time, and duration with and without waiting for people.

### Orchestrator API

| Endpoint | Purpose | Token |
|---|---|---|
| `POST /api/runs` | Start a run | Yes |
| `GET /api/runs/{id}` | Status and steps | No |
| `GET /api/runs/{id}/events` | Audit trail | No |
| `GET /api/runs/{id}/artifacts/{step}` | Output of a step | No |
| `POST /api/runs/{id}/approve` | Approve or reject the plan or release | Yes |
| `POST /api/runs/{id}/clarify` | Answer questions | Yes |
| `POST /api/runs/{id}/replan` | Change the requirement | Yes |
| `POST /api/runs/{id}/retry` | Try a failed step again | Yes |
| `POST /api/runs/{id}/cancel` | Stop safely | Yes |
| `GET /api/metrics` | Metrics | No |

## 10. URL shortener

| Endpoint | Purpose | Added by run |
|---|---|---|
| `POST /api/links` | Create a link | `111f66dd`; expiry in `cdf80cf6` |
| `GET /r/{code}` | 302 redirect; 404 unknown; 410 expired | `111f66dd`; 410 in `cdf80cf6` |
| `GET /api/links/{code}/analytics` | Click count and expiry | `111f66dd` |
| `PATCH /api/links/{code}` | Set or replace the expiry | `79a2d99b` |
| `DELETE /api/links/{code}` | Delete permanently | `4d6320d4` |
| `GET /actuator/health` | Health | Skeleton |

```mermaid
sequenceDiagram
    actor V as Visitor
    participant S as URL shortener
    participant DB as shortener-links
    V->>S: GET /r/Qw7Lm2p
    S->>DB: GetItem, consistent read
    alt No such link
        S-->>V: 404
    else Expired
        S-->>V: 410, click not counted
    else Valid
        S->>DB: UpdateItem clicks + 1, only if the link exists
        Note over S,DB: If counting fails, log it and still redirect
        S-->>V: 302 to the original URL, no-store
    end
```

- **Codes** are random, inserted only if unused, with up to 5 attempts.
- **Updates and deletes** are single conditional writes. They cannot lose a click or bring back a deleted link.
- **URLs** must be `http` or `https`, at most 2048 characters, and not a private or loopback address.
- **Creating links** is limited to 60 requests per client in 60 seconds.

The full API is in [target/README.md](../target/README.md).

## 11. Decisions and trade-offs

| Decision | Why | Cost |
|---|---|---|
| Java decides the order, not a model | Predictable, testable, explainable | New step types need code |
| Custom engine, not Step Functions or Temporal | Small, and runs on a laptop | Durability and scaling are our problem |
| Agents return text and have no tools | They cannot run commands | They cannot try an idea before the build |
| Tests written without seeing the code | Independent check | Few unit tests of single classes |
| Two human approvals | Wrong plans stop early, and nothing ships unseen | Waiting time |
| Architecture and impact in parallel | Faster | They can name different classes |
| Docs and review in parallel | Faster | The reviewer does not see the new README |
| DynamoDB | Conditional and atomic writes, no server to run | Reports need scans |

## 12. Limits

- One machine, one orchestrator process, macOS only. Artifacts are local files.
- The applications run with the AWS profile you give them. Use a least-privilege one.
- The reviewer token is shared and the name is typed in, so an approval does not prove who made it.
- The audit trail reveals tampering only if someone checks the hashes, and someone with write access could rebuild it.
- DynamoDB Local listens on all network interfaces.
- The shortener has no login and no body size limit, and only creating links is rate limited.

## 13. Path to production

Suggested, not built:

```mermaid
flowchart LR
    users(["Users"]) --> gw["API Gateway and WAF<br/>shared rate limits"]
    gw --> app["Shortener<br/>Lambda or Fargate"]
    app --> ddb[("DynamoDB")]
    app --> q["SQS"] --> worker["Click counter"] --> ddb
    team(["Reviewers"]) --> sso["Single sign-on"] --> orc["Orchestrator<br/>Fargate"]
    orc --> br["Bedrock"]
    orc --> iso["Isolated build service"]
    orc --> s3[("S3<br/>artifacts")]
    orc --> ddb2[("DynamoDB<br/>runs and events")]
```

| Prototype | Production | Why |
|---|---|---|
| Broad AWS profile | Least-privilege role for each application | Limit damage |
| One writer | Version checks on each write | Several orchestrator instances |
| Local artifact files | S3 with versioning and retention | Durable, protected evidence |
| Count during the redirect | SQS and a consumer that ignores duplicates | Redirects do not wait for analytics |
| Laptop | Lambda or Fargate, defined with CDK | Availability |
| Limit in memory | API Gateway or WAF | Shared by all instances |
| Shared token | Company single sign-on with roles | Real identity |
| `sandbox-exec` | Isolated, single-use build machines | Stronger isolation |
| Local logs | CloudWatch with alarms | Monitoring |

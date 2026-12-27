# URL shortener with an agentic delivery orchestrator

A requirement goes in. AI agents analyse it, design, code, test, review and document the change. Plain Java code decides the order, runs the checks and stops bad work. A person approves the plan and the release before anything is applied.

The product it built, and then changed three times, is a working URL shortener.

| | |
|---|---|
| **Orchestrator** | Java 21, Spring Boot, AWS DynamoDB |
| **URL shortener** | Java 21, Spring Boot, AWS DynamoDB; written by the agents |
| **Dashboard** | Angular |
| **Models** | Claude Opus 5.6 or a local open model |

**Contents:** [Architecture](#architecture) · [Results](#results) · [Any OS](#run-on-windows-macos-or-linux) · [Quick look](#quick-look-the-shortener-only) · [Full setup](#full-setup) · [Run](#run-the-orchestrator) · [Tests](#tests) · [Troubleshooting](#troubleshooting) · [Limits](#known-limits)

More detail: [architecture](docs/ARCHITECTURE.md) · [engineering summary](docs/SUMMARY.md) · [requirement coverage](docs/REQUIREMENTS_TRACE.md) · [shortener API](target/README.md)

## Architecture

```mermaid
flowchart LR
    person(["Person"])
    subgraph mac["Your Mac"]
        web["Dashboard<br/>Angular :4200"]
        orc["Orchestrator<br/>Spring Boot :8080"]
        sandbox["Sandbox<br/>throw-away copy of target/"]
        ddblocal[("DynamoDB Local<br/>:8000, tests only")]
        target["URL shortener<br/>target/ :8081"]
        ollama["Ollama :11434<br/>optional"]
    end
    claude["Claude<br/>Claude Code login or Bedrock"]
    subgraph aws["AWS us-west-2"]
        runs[("orchestrator_runs<br/>orchestrator_events")]
        links[("shortener-links")]
    end
    person -->|"requirement, answers, approvals"| web
    web --> orc
    orc -->|"prompts"| claude
    orc -.->|"local mode"| ollama
    orc -->|"state and audit events"| runs
    orc -->|"compile and test"| sandbox
    sandbox --> ddblocal
    orc ==>|"only after release approval"| target
    target --> links
```

How one requirement moves through the system:

```mermaid
flowchart TD
    req["requirements"] -->|"unclear"| ask{{"Person answers"}}
    ask -->|"new revision"| req
    req --> arch["architecture"]
    req --> impact["impact"]
    arch --> plan["plan"]
    impact --> plan
    plan --> a1{{"Approval 1: plan"}}
    a1 --> code["code"]
    a1 --> tests["tests"]
    code --> build["build and test<br/>in the sandbox"]
    tests --> build
    build -->|"failed, up to 3 repairs"| code
    build -->|"still failing"| rb["rolled back"]
    build --> docs["docs"]
    build --> review["review"]
    docs --> a2{{"Approval 2: release"}}
    review --> a2
    a2 --> done["files written to target/"]
```

Boxes side by side run in parallel. [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) has the component, sequence, state, security, data and production diagrams.

## Results

| Scenario | Requirement | Run | Tests passed |
|---|---|---|---|
| Greenfield | Build the shortener from an empty skeleton | `111f66dd` | 78 |
| Brownfield | Add optional link expiry | `cdf80cf6` | 116 |
| Brownfield | Change the expiry of an existing link | `79a2d99b` | 181 |
| Ambiguous | "Let users delete their links." The agents first asked who may delete a link | `4d6320d4` | 215 |

Each release was also checked by hand against AWS DynamoDB. The greenfield run needed one human fix, to the sandbox and not to the generated code.

Overall 4 of 10 runs succeeded: 4 of 4 with Claude, 0 of 6 with the local 7b model, whose code never passed the build. No failed run changed `target/`. See the [engineering summary](docs/SUMMARY.md) for what went wrong and why.

## Run on Windows, macOS or Linux

Needs JDK 21 or newer, Maven, Docker (running) and Node.js. No AWS account: data is kept in DynamoDB Local in Docker. To start runs you also need Claude Code, signed in (mode `claude`).

```sh
java scripts/Run.java start     # first start downloads images and dependencies
java scripts/Run.java stop      # data is kept
```

This starts the shortener (:8081), the orchestrator (:8080) and the dashboard (http://localhost:4200). Paste the contents of `runs/reviewer-token` into the **Token** box, then follow steps 4 to 7 of [Run the orchestrator](#run-the-orchestrator). After approving a release, run `stop` and `start` again to run the new shortener. Logs are in `runs/`.

Options: `--no-web` skips the dashboard, `--aws` uses AWS DynamoDB as described in [Full setup](#full-setup).

Generated code is tested in a Docker container that sees only a copy of the project and a read-only Maven cache, and has no network except its own DynamoDB Local. On macOS `sandbox-exec` is used instead; set `app.sandbox=docker` to use Docker there too.

## Quick look: the shortener only

Needs JDK 21, Maven and Docker. No AWS account and no AI model.

```sh
docker run --rm -d -p 8000:8000 --name ddb amazon/dynamodb-local
mvn -f target/pom.xml -DskipTests package
java -jar target/target/shortener-0.1.0.jar
```

In another terminal:

```sh
curl -X POST localhost:8081/api/links -H 'Content-Type: application/json' \
  -d '{"url":"https://example.com/some/page","expiresInDays":7}'
# {"code":"Qw7Lm2p","shortUrl":"http://localhost:8081/r/Qw7Lm2p","expiresAt":"..."}

curl -i localhost:8081/r/Qw7Lm2p                      # 302 redirect; use the code you got
curl localhost:8081/api/links/Qw7Lm2p/analytics       # {"code":"Qw7Lm2p","clicks":1,...}
curl -X PATCH localhost:8081/api/links/Qw7Lm2p -H 'Content-Type: application/json' -d '{"expiresInDays":30}'
curl -i -X DELETE localhost:8081/api/links/Qw7Lm2p    # 204
```

Stop the application with Ctrl-C and the database with `docker stop ddb`. If you go on to the full setup, stop the container first: both use port 8000.

## Full setup

These are the original macOS instructions, with data in AWS. For Windows or Linux, see [Run on Windows, macOS or Linux](#run-on-windows-macos-or-linux).

1. **Tools.** Install Homebrew's JDK 21 and Maven, Node.js, Python 3 and the AWS CLI.
   ```sh
   brew install openjdk@21 maven node awscli
   export JAVA_HOME="$(brew --prefix openjdk@21)" PATH="$(brew --prefix openjdk@21)/bin:$PATH"
   ```
2. **DynamoDB Local.** [Download it](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/DynamoDBLocal.DownloadingAndRunning.html) and unpack it so that `~/.local/dynamodb-local/DynamoDBLocal.jar` exists. For another folder, set `DYNAMODB_LOCAL`. It is used only to test generated code.
3. **AWS.** Create a profile named `dev` with access to DynamoDB in `us-west-2`. The applications create their own tables, and requests are billed to your account.
   ```sh
   aws configure --profile dev
   ```
   Prefer a user limited to these actions on tables `orchestrator_*` and `shortener-links`: `dynamodb:CreateTable`, `DescribeTable`, `GetItem`, `PutItem`, `UpdateItem`, `DeleteItem`, `Query`, `Scan`. To use another profile name, change `app.dynamodb.profile` in `orchestrator/src/main/resources/application.properties`.
4. **A model.** Choose one:

   | Mode | Setup | Notes |
   |---|---|---|
   | `claude` | Install Claude Code and sign in with `claude` | Used for all successful runs. Personal use on your own machine only |
   | `live` | Profile `bedrock-dev`, not root, with access to the model on Amazon Bedrock | For shared or deployed use. Not proven yet: Bedrock is blocked on the author's account |
   | `local` | `brew install ollama`, then `ollama pull qwen2.5-coder:7b` with Ollama running | Free and offline, but its code has never passed the build |

## Run the orchestrator

1. **Start the backend.** This starts DynamoDB Local, Ollama if installed, and the orchestrator. The first start needs internet and runs the shortener's tests once.
   ```sh
   scripts/start.sh
   ```
2. **Start the dashboard** in another terminal, then open http://localhost:4200.
   ```sh
   cd web && npm install && npm start
   ```
3. **Copy the reviewer token** and paste it into the **Token** box. It is created on first start and stays on your machine. Anyone who has it can approve changes, so do not share it.
   ```sh
   pbcopy < runs/reviewer-token
   ```
4. **Start a run.** Fill in your name, a scenario name such as `body-limit`, the mode, and a requirement, then click **Start**. For example:
   ```
   Reject request bodies larger than 10 KB with status 413 and a JSON error. All existing behaviour and tests must stay the same.
   ```
5. **Answer questions** if the run stops at `WAITING_INPUT`: type the answers and click **Send answers**. The run starts again as a new revision.
6. **Approve the plan.** Read the requirements, impact and plan shown in the approval box, give a reason, then approve or reject.
7. **Approve the release.** Check the build result and review findings. Only now are the files written to `target/`.
8. **Run the shortener** on http://localhost:8081. This keeps it on your machine, because it has no login.
   ```sh
   mvn -f target/pom.xml -DskipTests package
   SERVER_ADDRESS=127.0.0.1 AWS_PROFILE=dev java -jar target/target/shortener-0.1.0.jar --app.dynamodb.endpoint=
   ```
9. **Stop.** Press Ctrl-C for the dashboard and shortener, then:
   ```sh
   scripts/stop.sh
   ```

The command line can do everything except approve:

```sh
scripts/orc.py start body-limit "Reject request bodies larger than 10 KB ..." --claude
scripts/orc.py status RUN_ID
scripts/orc.py show RUN_ID plan      # output of any step
scripts/orc.py events RUN_ID         # audit trail
scripts/orc.py metrics
```

## Tests

DynamoDB Local must be running on port 8000; `scripts/start.sh` starts it.

```sh
mvn -f orchestrator/pom.xml test   # 19 tests, one per sandbox is skipped on the other OS; run Run.java start once first
mvn -f target/pom.xml test         # 215 generated tests: API, expiry, deletion, races, failures, rate limit
```

The dashboard has no automated tests in the repository. `cd web && npm run build` checks that it compiles.

## Repository

| Folder | Contents |
|---|---|
| `orchestrator/` | Workflow engine, agents, gates, approvals, sandbox, API |
| `target/` | The URL shortener written by the agents |
| `web/` | Angular dashboard |
| `scripts/` | Start, stop and command line client |
| `docs/` | Architecture, summary, requirement coverage, original task plan |
| `runs/` | Created at run time and not in git: logs, artifacts, reviewer token |

## Troubleshooting

| Problem | Fix |
|---|---|
| `DynamoDB Local did not start` | Check `~/.local/dynamodb-local`, and that nothing else uses port 8000 |
| `orchestrator did not start` | Read `runs/orchestrator.log`. Usually the `dev` profile is missing, expired or lacks access |
| `Missing or wrong reviewer token` | Copy the token again |
| A step shows `FAILED` | Read its message in the audit trail, fix the cause, then click **Retry** |
| Changed Java code has no effect | `scripts/stop.sh`, then `scripts/start.sh`. A running orchestrator is not replaced |

Logs are in `runs/`.

## Known limits

- One machine and one orchestrator process.
- The sandbox limits what generated code can do; it is not a hardened sandbox.
- DynamoDB Local listens on all network interfaces, so use a trusted network.
- The reviewer token is shared and the name is typed in, so an approval does not prove who made it.
- The audit trail is hash-chained but not tamper-proof.
- Docs and review run in parallel, so the reviewer wrongly reports that the README was not updated.
- The shortener has no login: anyone who knows a code can change that link's expiry or delete it.
- The shortener has no request body size limit, and only creating links is rate limited, per IP address and per instance. Fix these before exposing it.

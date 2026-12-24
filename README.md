# URL shortener with an agentic delivery orchestrator

A requirement goes in; AI agents design, code, test and document it; automated gates check the work; a person approves before anything is applied.

Apps run on your machine and keep data in AWS DynamoDB (`us-west-2`, profile `dev`). Tests of generated code use a throw-away DynamoDB Local. Claude on Amazon Bedrock is the model; `local` mode replaces it with an open model on your machine. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Prerequisites

- macOS (the build sandbox uses `sandbox-exec`)
- JDK 21 and Maven: `brew install openjdk@21 maven`
- Node.js and npm
- [DynamoDB Local](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/DynamoDBLocal.DownloadingAndRunning.html) unpacked in `~/.local/dynamodb-local` (tests of generated code only)
- AWS CLI, and a profile named `dev` with DynamoDB access in `us-west-2`. Change the name in `orchestrator/src/main/resources/application.properties`. Prefer a least-privilege user; DynamoDB requests are billed
- A model, one of:
  - local: `brew install ollama && ollama pull qwen2.5-coder:7b` (free; often writes code that fails the build)
  - Amazon Bedrock: a profile `bedrock-dev` (not root) allowed to invoke the model, with model access enabled on the account

## Run

1. Start the orchestrator (also DynamoDB Local on :8000 and Ollama). The first build needs internet; it creates the AWS tables `orchestrator_runs` and `orchestrator_events`.
   ```sh
   scripts/start.sh
   ```
2. Start the dashboard on http://localhost:4200.
   ```sh
   (cd web && npm install && npm start)
   ```
3. Start a run. Use `--local` for Ollama; leave it out for Bedrock.
   ```sh
   scripts/orc.py start greenfield "Build the URL shortener from the empty skeleton. POST /api/links ..." --local
   scripts/orc.py status RUN_ID
   ```
4. If it stops at `WAITING_INPUT`, read the questions and answer.
   ```sh
   scripts/orc.py show RUN_ID requirements
   scripts/orc.py answer RUN_ID "your answers"
   ```
5. At `WAITING_APPROVAL`, review, then decide. There are two approvals: plan and release.
   ```sh
   scripts/orc.py show RUN_ID plan
   scripts/orc.py approve RUN_ID your-name "reason"
   ```
6. Only after release approval are the files written to `target/`. Then run the shortener on :8081.
   ```sh
   APP_DYNAMODB_ENDPOINT= AWS_PROFILE=dev mvn -f target/pom.xml spring-boot:run
   ```
7. Stop. The shortener and dashboard stop with Ctrl-C.
   ```sh
   scripts/stop.sh
   ```

The dashboard asks for the token in `runs/reviewer-token`. Logs are in `runs/`; `runs/model-code.log` shows the local model's reply as it is written.

## Status

The orchestrator and its tests work. No local-model run has yet produced shortener code that compiles, so `target/` is still the skeleton and runs have ended in `ROLLED_BACK`. Bedrock is blocked on the author's account. The brownfield and ambiguous scenarios have not been run.

## Test

```sh
mvn -f orchestrator/pom.xml test   # graph, approvals, retry, rollback, re-plan, sandbox
```

## Known limits

- One machine, one orchestrator process.
- The sandbox limits generated code; it is not a hardened sandbox.
- DynamoDB Local listens on all network interfaces; run on a trusted network.
- The reviewer token identifies no individual; the reviewer name is self-declared.
- The audit trail is hash-chained but not tamper-proof.
- Replay needs a recording from an earlier live run.

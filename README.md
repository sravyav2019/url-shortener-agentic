# URL shortener with an agentic delivery orchestrator

A requirement goes in; AI agents design, code, test and document it; automated gates check the work; a person approves before anything is applied.

Apps run on your machine and keep data in AWS DynamoDB (`us-west-2`, profile `dev`). Tests of generated code use a throw-away DynamoDB Local. Agents use Claude on Amazon Bedrock (`live`), Claude through your own Claude Code login (`claude`), or an open model on your machine (`local`). See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Prerequisites

- macOS (the build sandbox uses `sandbox-exec`)
- JDK 21 and Maven: `brew install openjdk@21 maven`
- Node.js and npm
- [DynamoDB Local](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/DynamoDBLocal.DownloadingAndRunning.html) unpacked in `~/.local/dynamodb-local` (tests of generated code only)
- AWS CLI, and a profile named `dev` with DynamoDB access in `us-west-2`. Change the name in `orchestrator/src/main/resources/application.properties`. Prefer a least-privilege user; DynamoDB requests are billed
- A model, one of:
  - local: `brew install ollama && ollama pull qwen2.5-coder:7b` (free; often writes code that fails the build)
  - your own Claude login: install Claude Code and sign in with `claude`. Personal use on your own machine only; for anything shared or deployed use Bedrock or an API key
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
3. Start a run. Use `--claude` for your Claude login or `--local` for Ollama; leave both out for Bedrock.
   ```sh
   scripts/orc.py start greenfield "Build the URL shortener from the empty skeleton. POST /api/links ..." --claude
   scripts/orc.py status RUN_ID
   ```
4. If it stops at `WAITING_INPUT`, read the questions and answer.
   ```sh
   scripts/orc.py show RUN_ID requirements
   scripts/orc.py answer RUN_ID "your answers"
   ```
5. At `WAITING_APPROVAL`, open the run in the dashboard. It shows what you are approving; enter the token, your name and a reason, then approve or reject. There are two approvals: plan and release.
6. Only after release approval are the files written to `target/`. Then run the shortener on :8081.
   ```sh
   mvn -f target/pom.xml -DskipTests package
   SERVER_ADDRESS=127.0.0.1 AWS_PROFILE=dev java -jar target/target/shortener-0.1.0.jar --app.dynamodb.endpoint=
   ```
   It creates the AWS table `shortener-links`. It has no login, so the address setting keeps it on this machine. See [target/README.md](target/README.md) for the API and example calls.
7. Stop. The shortener and dashboard stop with Ctrl-C.
   ```sh
   scripts/stop.sh
   ```

The dashboard asks for the token in `runs/reviewer-token`. Logs are in `runs/`; `runs/model-code.log` shows the local model's reply as it is written.

## Status

- Greenfield: done. Run `111f66dd` (mode `claude`, Claude Opus 5.6) built the shortener now in `target/`. All 78 of its tests pass in the sandbox, the review found no blockers, and create, redirect, analytics, URL checks and the rate limit were checked by hand against AWS DynamoDB.
- That run needed one human fix. Its first build passed 75 of 78 tests; the other 3 failed because the sandbox stopped Mockito from starting. The sandbox runner was fixed and the run retried. The generated code was not edited.
- Local model: every completed `qwen2.5-coder:7b` run was rolled back at the build gate.
- Bedrock is blocked on the author's account, so `live` mode is unproven.
- Brownfield: done. Run `cdf80cf6` added optional link expiry to the existing code. The first build passed all 116 tests, 78 of them existing and unchanged. Checked by hand against AWS DynamoDB, including a link created before the change.
- Second brownfield run: `79a2d99b` added `PATCH /api/links/{code}` to change an expiry. Started and approved in the dashboard. The first build passed all 181 tests, 116 of them existing and unchanged, and it was checked by hand against AWS DynamoDB.
- Ambiguous: done. Run `4d6320d4` was asked only to "Let users delete their links." It stopped to ask who may delete a link, then built `DELETE /api/links/{code}` from the answer. The first build passed all 215 tests, and it was checked by hand against AWS DynamoDB.

Results, limitations and trade-offs are in [docs/SUMMARY.md](docs/SUMMARY.md).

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
- The generated shortener limits creates per IP address and per instance; behind a load balancer all users would share one limit.
- The shortener has no request body size limit. A very large body is read into memory before it is rejected. `PATCH` and `DELETE` have no rate limit, and anyone who knows a code can change that link's expiry or delete it. Fix these before exposing the app.
- Docs and review run in parallel, so the reviewer does not see the new README.
- Replay needs a recording from an earlier live run.

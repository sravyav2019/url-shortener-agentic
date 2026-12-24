# Engineering summary

Figures are from the stored run records and test output, taken on 24 December 2026.

## What was built

An orchestrator that takes a plain-language requirement and drives AI agents through requirements, architecture, impact analysis, plan, code, tests, build, docs and review. Java code decides the order, runs the checks and stops the work when they fail. A person approves the plan and the release. The product it built and then changed is a URL shortener on AWS DynamoDB.

## Results by scenario

| Scenario | Run | Outcome | Tests passed | Agent and build time |
|---|---|---|---|---|
| Greenfield: build from an empty skeleton | `111f66dd` | Released | 78 | 5 min 37 s |
| Brownfield: add link expiry | `cdf80cf6` | Released, first build | 116 | 2 min 42 s |
| Brownfield: change an expiry | `79a2d99b` | Released, first build | 181 | 3 min 6 s |
| Ambiguous: "Let users delete their links." | `4d6320d4` | Asked a question, then released, first build | 215 | 3 min 14 s |

Time waiting for a person is excluded. Later test counts include all the earlier tests, which no run changed. Each release was then checked by hand against AWS DynamoDB, including links created by earlier versions.

In the ambiguous run the agents stopped before any design work and asked who may delete a link, because the application has no users. The answer created revision 2 of the run, which carried the accepted limitation into the plan and the README.

## What did not work

| Attempt | Result |
|---|---|
| Six runs with the local model `qwen2.5-coder:7b` (`local` mode) | None released. Five rolled back at the build gate; one plan was rejected by a person because it dropped requirements |
| An earlier run with the 14b model | Too slow on a 16 GB machine; never finished and not counted below |
| Claude on Amazon Bedrock (`live` mode) | Blocked on the AWS account, so unproven |

All four released runs used Claude Opus 5.6 through a personal Claude Code login. Overall 4 of 10 runs succeeded: 0 of 6 local, 4 of 4 with Claude. The sample is small and the two groups did not run the same version of the orchestrator, so this is not a controlled comparison.

No failed run changed `target/`.

## Where a person had to step in

- **Greenfield build.** The first build passed 75 of 78 tests. The other 3 failed because the sandbox stopped Mockito from starting. The sandbox runner and the engine's handling of a "no change needed" reply were fixed, and the run was retried. The generated code was not edited.
- **Approvals.** Plan and release of every released run were approved by a person: the first two runs through the command line, the last two in the dashboard. Command line approval has since been removed.
- **Review findings.** In three runs the reviewer reported that the README had not been updated. It had: docs and review run at the same time, so the reviewer cannot see it. A person compared the files each time.

## How control works

| Need | Implementation |
|---|---|
| Unclear request | Run pauses until a person answers |
| Wrong plan | Plan approval, tied to a hash of the design, impact and plan |
| Broken code | Compile and test in a macOS sandbox with no internet, home directory or AWS keys |
| Repeated failure | At most 3 repairs, then rollback |
| Unapproved change | Files reach `target/` only after release approval |
| Crash or restart | State and audit event saved in one DynamoDB transaction, so runs resume |
| Traceability | Every event records who, what, when and why, and is chained to the previous one by hash |

## Testing

- Orchestrator: 18 tests covering the graph, approvals, retry, repair, rollback, re-planning and the sandbox.
- Shortener: 215 generated tests, run in the sandbox against DynamoDB Local.
- Dashboard: approval, rejection, question and error handling checked in Chrome with simulated server replies, then used for two real runs. There is no automated dashboard test in the repository.

## Known limitations

Shortener, to fix before it is exposed to anyone else:

- No login. Anyone who knows a code can change that link's expiry or permanently delete it.
- No request body size limit, and no rate limit on changing or deleting links.
- The create limit is per IP address and per instance. Behind a load balancer all users would share it.

Orchestrator:

- One machine and one process; artifacts are local files.
- The reviewer token is shared and the reviewer name is typed in, so an approval does not prove who made it.
- The audit log shows tampering only if someone checks the hashes, and it is not tamper-proof.
- The applications run with the AWS account root profile. Use a least-privilege role instead.
- `claude` mode is for personal use on one machine. A shared or deployed version needs Bedrock or an API key.

## Main trade-offs

| Choice | Gain | Cost |
|---|---|---|
| Custom engine instead of Step Functions or Temporal | Small, easy to explain and run locally | Durability and scaling are our problem |
| Agents only return text, with no tools | They cannot run commands or approve their own work | They cannot test an idea before the build |
| Tests written without seeing the code | Tests check the contract, not the implementation | Fewer unit tests of single classes |
| Architecture and impact in parallel | Faster | They can name different classes, as in the greenfield run |
| Docs and review in parallel | Faster | False README findings |

## Next steps

1. Run review after docs, and impact after architecture.
2. Add a request size limit and rate limits for `PATCH` and `DELETE`.
3. Replace the root profile with a least-privilege role, and the shared token with single sign-on.
4. Prove `live` mode once Bedrock access is granted.
5. Add an automated dashboard test.

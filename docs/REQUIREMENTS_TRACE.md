# Requirement coverage

Engine behaviour is covered by `orchestrator` tests. The greenfield scenario is complete (run `111f66dd`, 78 of 78 generated tests pass). The brownfield scenario is complete (run `cdf80cf6`, 116 of 116 tests pass; run `79a2d99b`, 181 of 181). The ambiguous scenario is complete (run `4d6320d4`, 215 of 215). See [SUMMARY.md](SUMMARY.md).

| Requirement | Where in the design | Planned in |
|---|---|---|
| Requirement understanding | Requirements agent, clarification | Day 2, 2-3h |
| Task decomposition | Planner agent | Day 1, 4-6h |
| Brownfield codebase reasoning | Architecture and impact agent | Day 2, 0-2h |
| Orchestration | Architecture sections 3 to 6 | Day 1, 1-4h |
| Code, API and schema, tests, docs | Architecture sections 7, 9 and 10; API and table schema in `target/README.md` | Days 1-2 |
| Validation and risk control | Architecture sections 6, 8 and 12 | Day 1 |
| Controlled autonomy | Approvals, guardrails | Day 1, 1-4h |
| Final engineering summary | `docs/SUMMARY.md` | Day 2, 5-8h |
| Three scenarios | Task plan | Days 1-2 |
| Setup, testing approach, limitations, trade-offs | README and docs | Day 2, 5-8h |

Java, Angular and Bedrock are our choices; the assignment does not require them.

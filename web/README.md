# Dashboard

Angular dashboard for the orchestrator: start a run, follow its steps, answer questions, and approve or reject the plan and the release.

Start the orchestrator first (`scripts/start.sh` in the repository root), then:

```sh
npm install
npm start
```

Open http://localhost:4200. Requests to `/api` are passed to the orchestrator on port 8080, as set in `proxy.conf.json`. See the [main README](../README.md) for the full steps.

`npm run build` compiles the application into `dist/`.

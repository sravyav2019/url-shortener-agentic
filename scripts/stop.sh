#!/bin/sh
# Stops only the processes that start.sh started.
cd "$(dirname "$0")/.."
for name in web ollama orchestrator ddb-orchestrator ddb-target; do
  [ -f "runs/$name.pid" ] || continue
  kill "$(cat "runs/$name.pid")" 2>/dev/null && echo "stopped $name"
  rm "runs/$name.pid"
done

#!/bin/sh
# Starts the orchestrator (data in AWS DynamoDB) and a local DynamoDB for sandbox tests only. Stop with scripts/stop.sh
set -e
cd "$(dirname "$0")/.."
ROOT=$(pwd)
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
JAVA="$JAVA_HOME/bin/java"
DDB="${DYNAMODB_LOCAL:-$HOME/.local/dynamodb-local}"
mkdir -p runs/ddb-target

mvn -q -B -f target/pom.xml -DskipTests package     # also fills the Maven cache for offline sandbox builds
# Never replace the jar under a running orchestrator: later class loading would fail.
if ! { [ -f runs/orchestrator.pid ] && kill -0 "$(cat runs/orchestrator.pid)" 2>/dev/null; }; then
  mvn -q -B -f orchestrator/pom.xml -DskipTests package
fi

start() { # name, directory, command...
  name=$1; dir=$2; shift 2
  if [ -f "runs/$name.pid" ] && kill -0 "$(cat "runs/$name.pid")" 2>/dev/null; then echo "$name already running"; return; fi
  (cd "$dir" && exec nohup "$@" > "$ROOT/runs/$name.log" 2>&1) &
  echo $! > "runs/$name.pid"
  echo "started $name"
}

start ddb-target "$DDB" "$JAVA" -Djava.library.path=DynamoDBLocal_lib -jar DynamoDBLocal.jar -port 8000 -dbPath "$ROOT/runs/ddb-target" -disableTelemetry
for port in 8000; do
  i=0
  until curl -s -o /dev/null "http://localhost:$port"; do
    i=$((i+1)); [ $i -gt 30 ] && { echo "DynamoDB Local did not start on $port, see runs/"; exit 1; }
    sleep 1
  done
done
# Maven downloads its test runner only when tests run, and the sandbox has no internet. Needed once per machine.
if [ ! -d "$HOME/.m2/repository/org/apache/maven/surefire/surefire-junit-platform" ]; then
  echo "first start: running the shortener tests once to fill the Maven cache"
  mvn -q -B -f target/pom.xml test > runs/first-test.log 2>&1 || { echo "shortener tests failed, see runs/first-test.log"; exit 1; }
fi
command -v ollama >/dev/null && start ollama . ollama serve
start orchestrator orchestrator "$JAVA" -jar target/orchestrator-0.1.0.jar

i=0
until curl -fs http://localhost:8080/api/metrics >/dev/null 2>&1; do
  i=$((i+1)); [ $i -gt 60 ] && { echo "orchestrator did not start, see runs/orchestrator.log"; exit 1; }
  sleep 1
done
echo "ready: http://localhost:8080"

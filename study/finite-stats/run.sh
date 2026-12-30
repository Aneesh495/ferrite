#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
: "${GROOVY_JAR:?Set GROOVY_JAR to the standalone Groovy runtime jar}"
test -f "$GROOVY_JAR"
classes="$(mktemp -d)"
trap 'rm -rf "$classes"' EXIT
# Compile the exact three packaged native query classes and entrypoint.
# Do not import any compiled application classes from the installed server.
java -cp "$GROOVY_JAR" org.codehaus.groovy.tools.FileSystemCompiler -d "$classes" \
  "$root/src/main/groovy/org/ferrite/query/AggregationType.groovy" \
  "$root/src/main/groovy/org/ferrite/query/FiniteDyadicSum.groovy" \
  "$root/src/main/groovy/org/ferrite/query/WindowSummary.groovy" \
  "$root/study/finite-stats/FiniteStatsCli.groovy"
java -cp "$GROOVY_JAR:$classes" FiniteStatsCli "$@"

#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
: "${GROOVY_JAR:?Set GROOVY_JAR to the standalone Groovy runtime jar}"
test -f "$GROOVY_JAR"
exec java -cp "$GROOVY_JAR" groovy.ui.GroovyMain -cp "$root/src/main/groovy" "$root/study/finite-stats/FiniteStatsCli.groovy" "$@"

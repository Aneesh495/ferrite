#!/usr/bin/env bash
set -euo pipefail
dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
cat > "$tmp/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
if [[ "$1" == --config && "$3" == pull && "$4" == "$EXPECTED_REF" ]]; then
  test -z "${DOCKER_AUTH_CONFIG+x}"
  jq -e '. == {"auths":{"ghcr.io":{}}}' "$2/config.json" >/dev/null
  touch "$VERIFIED_CONFIG"
  exit 89
fi
# Allow the smoke's normal cleanup commands, but not a build or a run.
[[ "$1" == logs || "$1" == rm || "$1" == volume ]]
MOCK
chmod +x "$tmp/docker"
export EXPECTED_REF="ghcr.io/aneesh495/ferrite-server@sha256:$(printf '%064d' 0)"
export VERIFIED_CONFIG="$tmp/pass"
status=0
# Deliberately fake credential config: no secrets and no real Docker process.
DOCKER_AUTH_CONFIG='{"auths":{"ghcr.io":{"auth":"fixture"}}}' PATH="$tmp:$PATH" \
  bash "$dir/container-smoke.sh" --registry-image "$EXPECTED_REF" || status=$?
test "$status" -eq 89
test -f "$VERIFIED_CONFIG"

# An already built preview must run by exact local tag, with no pull or build.
cat > "$tmp/docker" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
if [[ "$1 $2" == "image inspect" && "$5" == "$EXPECTED_LOCAL" ]]; then
  touch "$VERIFIED_CONFIG"
  exit 90
fi
[[ "$1" == logs || "$1" == rm || "$1" == volume ]]
MOCK
export EXPECTED_LOCAL="ferrite-preview:1.0.0-preview.123.1"
rm "$VERIFIED_CONFIG"
status=0
PATH="$tmp:$PATH" bash "$dir/container-smoke.sh" --local-image "$EXPECTED_LOCAL" || status=$?
test "$status" -eq 1
test -f "$VERIFIED_CONFIG"

for ref in "latest" "ghcr.io/other/server:1.0.0-preview.123.1" "ferrite-preview:latest"; do
  status=0
  PATH="$tmp:$PATH" bash "$dir/container-smoke.sh" --local-image "$ref" || status=$?
  test "$status" -eq 2
done

#!/usr/bin/env bash
set -euo pipefail

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
registry_image=""
local_preview=""
if (( $# == 2 )) && [[ "$1" == --registry-image ]] &&
   [[ "$2" =~ ^ghcr[.]io/aneesh495/ferrite-server@sha256:[a-f0-9]{64}$ ]]; then
  registry_image="$2"
elif (( $# == 2 )) && [[ "$1" == --local-image ]] &&
     [[ "$2" =~ ^ferrite-preview:[0-9]+[.][0-9]+[.][0-9]+-preview[.][0-9]+[.][0-9]+$ ]]; then
  local_preview="$2"
elif (( $# != 0 )); then
  echo "Usage: $0 [--registry-image ghcr.io/aneesh495/ferrite-server@sha256:<64 lowercase hex digits> | --local-image ferrite-preview:<version>-preview.<run>.<attempt>]" >&2
  exit 2
fi
if [[ -z "$registry_image" && -z "$local_preview" ]]; then
  test -x "$root/build/install/ferrite/bin/ferrite"
fi
tmp="$(mktemp -d)"
suffix="${tmp##*.}"
name="ferrite-smoke-${suffix,,}"
local_image="ferrite-container-smoke:${suffix,,}"
image="${registry_image:-${local_preview:-$local_image}}"
volume="$name-data"
cleanup() {
  local status=$?
  if (( status != 0 )); then docker logs "$name" 2>&1 || true; fi
  docker rm -f "$name" >/dev/null 2>&1 || true
  docker volume rm "$volume" >/dev/null 2>&1 || true
  if [[ -z "$registry_image" && -z "$local_preview" ]]; then docker image rm "$local_image" >/dev/null 2>&1 || true; fi
  rm -rf -- "$tmp"
  return "$status"
}
trap cleanup EXIT
if [[ -n "$registry_image" ]]; then
  # An explicit empty registry entry also prevents Docker from auto-selecting
  # a default native credential helper when it finds no auth configuration.
  mkdir "$tmp/docker-config"
  printf '%s\n' '{"auths":{"ghcr.io":{}}}' > "$tmp/docker-config/config.json"
  env -u DOCKER_AUTH_CONFIG docker --config "$tmp/docker-config" pull "$image"
elif [[ -z "$local_preview" ]]; then
  cp -- "$root/packaging/Dockerfile" "$root/LICENSE" "$tmp/"
  cp -R -- "$root/build/install/ferrite" "$tmp/distribution"
  docker build --pull --tag "$local_image" "$tmp"
fi
test "$(docker image inspect --format '{{.Config.User}}' "$image")" = 10001:10001
docker volume create "$volume" >/dev/null

start() {
  docker run --detach --name "$name"     --read-only --tmpfs /tmp --cap-drop=ALL --security-opt=no-new-privileges     --mount "type=volume,source=$volume,target=/var/lib/ferrite"     --publish 127.0.0.1::8086 "$image" >/dev/null
  local address
  address="$(docker port "$name" 8086/tcp)"
  [[ "$address" == 127.0.0.1:* ]]
  endpoint="http://$address"
  for try in $(seq 1 30); do
    if curl --silent --fail --max-time 2 "$endpoint/health" >"$tmp/health.json" &&
       jq -e '.status == "UP"' "$tmp/health.json" >/dev/null; then return 0; fi
    sleep 1
  done
  echo "Ferrite did not become healthy." >&2
  return 1
}

verify_point() {
  curl --silent --show-error --fail --max-time 5     --get --data-urlencode 'metric=container_probe' "$endpoint/query" >"$tmp/point.json"
  jq -e '.points | length == 1 and .[0].value == 12.5' "$tmp/point.json" >/dev/null
}
start
test "$(docker exec "$name" id -u)" = 10001
status="$(curl --silent --show-error --fail --max-time 5 --output /dev/null --write-out '%{http_code}'   --header 'Content-Type: text/plain' --data-binary 'container_probe value=12.5' "$endpoint/write")"
test "$status" = 204
verify_point
docker stop --time 20 "$name" >/dev/null
docker rm "$name" >/dev/null
start
verify_point
echo "Ferrite container passed health, ingest, query, and volume recovery."

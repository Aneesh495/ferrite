#!/usr/bin/env bash
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
test "$GITHUB_REPOSITORY" = Aneesh495/ferrite
test "$(git -C "$root" rev-parse HEAD)" = "$CANDIDATE_SHA"
test -x "$root/build/install/ferrite/bin/ferrite"
version="$(sed -nE "s/^version = '([0-9]+[.][0-9]+[.][0-9]+)-SNAPSHOT'$/\1/p" "$root/build.gradle")"
[[ "$version" =~ ^[0-9]+[.][0-9]+[.][0-9]+$ ]]
[[ "$GITHUB_RUN_ID" =~ ^[0-9]+$ && "$GITHUB_RUN_ATTEMPT" =~ ^[0-9]+$ ]]
tag="$version-preview.$GITHUB_RUN_ID.$GITHUB_RUN_ATTEMPT"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
cp -- "$root/packaging/Dockerfile" "$root/LICENSE" "$tmp/"
cp -R -- "$root/build/install/ferrite" "$tmp/distribution"
image="ferrite-preview:$tag"
docker build --pull --tag "$image" \
  --label "org.opencontainers.image.source=https://github.com/Aneesh495/ferrite" \
  --label "org.opencontainers.image.revision=$CANDIDATE_SHA" \
  --label "org.opencontainers.image.version=$tag" \
  "$tmp"
bash "$root/packaging/container-smoke.sh" --local-image "$image"
printf 'local_image=%s\ntag=%s\n' "$image" "$tag" >>"$GITHUB_OUTPUT"

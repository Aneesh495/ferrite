# Ferrite server container candidate

The candidate wraps the existing Gradle installation in a pinned Temurin 21
runtime. The smoke test builds it locally; it does not push an image to a
registry. Use JDK 21, Docker, curl, and jq:

```sh
./gradlew --no-daemon installDist
bash packaging/container-smoke.sh
```

The test checks health, an HTTP insert and query, then stops the container and
reads the same point from a new container using its named volume. The server
runs as numeric user 10001 on a read-only root filesystem in the test. The
HTTP test port is published to localhost only. This is a standalone local
test, not production configuration; the binary Reactor port is not published.

## Gate a published image

On a clean runner, the same test can pull and exercise an exact GHCR manifest
without a Gradle build or registry login. Replace the placeholder below with
the digest reported by the registry after publishing:

```sh
digest=REPLACE_WITH_64_HEX_DIGITS
bash packaging/container-smoke.sh --registry-image \
  "ghcr.io/aneesh495/ferrite-server@sha256:$digest"
```

The CLI requires an immutable digest under the expected package name. It pulls
using an explicit empty registry auth entry, without Docker's environment
auth override, and runs that digest through the same unprivileged
HTTP and named-volume recovery checks. This command is a verification gate; it
does not create a package or change visibility.

# Ferrite server container candidate

The candidate wraps the existing Gradle installation in a pinned Temurin 21
runtime. The default smoke test builds it locally; it does not push an image to a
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

## Verified public preview

The [public preview](https://github.com/Aneesh495/ferrite/pkgs/container/ferrite-server)
`1.0.0-preview.50531562423.1` was built from
[`e04aada`](https://github.com/Aneesh495/ferrite/commit/e04aada9bd539204688e6868e13754df54ce96b7).
The [independent hosted smoke](https://github.com/Aneesh495/ferrite/actions/runs/50532099002)
pulled this exact Linux x86-64 image without registry credentials and confirmed
health, HTTP ingest/query, and recovery from the same named volume:

```sh
bash packaging/container-smoke.sh --registry-image \
  ghcr.io/aneesh495/ferrite-server@sha256:51c3be2363cbfcd9d58e1a7b07aeddb9c7fd6809d478df656e41235cce239df4
```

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

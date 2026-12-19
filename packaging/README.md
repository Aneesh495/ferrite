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

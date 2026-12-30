# Ferrite finite numeric source kit

A standalone offline CLI for the exact Groovy window summary implementation. The source kit contains the actual three native query classes, a small entrypoint, an independent Python reference, and deterministic packaging. It does not contain the server, telemetry integrations or production data.

Use Java 21 and the Groovy 4.0.24 runtime jar (the same version pinned in Ferrite). Each invocation compiles only the included native classes and CLI in a temporary directory; no installed server classes are loaded. For example:

```sh
export GROOVY_JAR=/absolute/path/to/groovy-4.0.24.jar
bash study/finite-stats/run.sh SUM 0x1.0p+53 1 1
python3 study/finite-stats/verify.py
python3 study/finite-stats/package.py ferrite-finite-stats-source.tar
```

The command accepts COUNT, SUM, MIN, MAX, AVG, STDDEV or LAST, followed by at most 256 finite binary64 inputs (decimal or hexadecimal Java floating-point syntax). Output is the exact 16-digit binary64 encoding; true result overflow is represented by the corresponding infinity bits. Empty input yields positive zero; STDDEV is sample standard deviation and yields zero for fewer than two observations. The optional --batch reads one vector per line, up to 512 lines. Malformed, nonfinite or oversized inputs fail with exit 2. Not a throughput benchmark or general live query service.

The independent verifier runs the actual source CLI from outside the checkout and checks exact bit results with rational arithmetic and a high-precision decimal square root. The source archive is deterministic, includes its SHA256SUMS, and can be checked and repacked after extraction. It requires the compatible Groovy runtime separately; no runtime dependencies are bundled.

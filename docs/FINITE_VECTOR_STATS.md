# Exact finite vector statistics

The finite SUM and AVG paths accumulate represented binary64 inputs exactly as signed integers in units of 2^-1074. A requested ratio is rounded once, to nearest with ties to even. The finite sample STDDEV path accumulates exact squares and compares squared rational values with integer rounding midpoints. It avoids constructing an intermediate floating-point variance that can overflow or underflow while the final deviation is representable. True output overflow still produces infinity. These are exact operations on represented finite inputs, not exact recovery of unrepresented source measurements.

Window aggregation keeps a summary per allocated window rather than a list of its samples. Existing window membership and ordering remain unchanged; the sample deviation uses the n-1 denominator and returns zero for fewer than two observations. Tests cover partitions, cancellation, extremes and subnormals. The ordinary legacy nonfinite path is retained for sum and mean; multi-sample window deviation with any nonfinite input is undefined (NaN).

The native rollup lab exposes fourteen fixed fictional cases covering seven aggregates and two widths; it is not a live server or a general throughput benchmark. The exact finite path deliberately spends more arithmetic on precision than primitive-array accumulation. The historical microbenchmark in the README does not measure this revised query path.

[Standalone finite numeric source kit](../study/finite-stats/README.md): independent exact bit-level CLI verification, deterministic source archive, and detached execution with the same Groovy runtime. No server or production telemetry is included.

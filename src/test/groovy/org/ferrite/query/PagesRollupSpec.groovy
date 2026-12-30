package org.ferrite.query

import groovy.json.JsonOutput
import org.ferrite.common.MetricPoint
import org.ferrite.common.TimeRange
import org.ferrite.common.TimeSeriesKey
import org.ferrite.storage.StorageEngine
import spock.lang.Specification
import java.nio.file.Files

/** Fixed fictional time-series samples. No server, client, network, or data collection. */
class PagesRollupSpec extends Specification {
    def "native tumbling rollups match independent fixed-cell reference"() {
        given:
        def dir = Files.createTempDirectory("ferrite-pages")
        def engine = new StorageEngine(dir, 1024 * 1024, false)
        def query = new QueryEngine(engine)
        def key = TimeSeriesKey.of("synthetic.measurement", [fixture: "pages"])
        List<List<Number>> samples = [[0,2],[250,8],[999,4],[1000,10],[1500,6],[1999,2],
                                      [2000,10],[2500,4],[2999,8],[4000,12],[4999,4]]
        samples.each { p -> engine.write(key, MetricPoint.of(p[0].longValue(), p[1].doubleValue())) }
        def widths = [1000L, 2000L]
        def modes = [AggregationType.COUNT, AggregationType.SUM, AggregationType.MIN, AggregationType.MAX, AggregationType.AVG, AggregationType.STDDEV, AggregationType.LAST]

        when:
        List<Map> captures = []
        widths.each { long width ->
            modes.each { AggregationType mode ->
                def pts = query.executeWindowed(key, TimeRange.allTime(), width, mode).series.get(key)
                def actual = pts.collect { p -> [start: p.timestamp, value: p.value] }
                // Independent per-bucket scanning, with explicit half-open boundaries.
                def reference = []
                for (long start = 0; start <= 4999; start += width) {
                    def group = samples.findAll { p -> p[0] >= start && p[0] < start + width }.collect { it[1].doubleValue() }
                    if (!group.isEmpty()) {
                        double value
                        switch (mode) {
                            case AggregationType.COUNT: value = group.size(); break
                            case AggregationType.SUM: value = group.sum(); break
                            case AggregationType.MIN: value = group.min(); break
                            case AggregationType.MAX: value = group.max(); break
                            case AggregationType.AVG: value = group.sum() / group.size(); break
                            case AggregationType.STDDEV:
                                double avg = group.sum() / group.size()
                                value = group.size() < 2 ? 0.0d : Math.sqrt(group.sum { v -> (v-avg)*(v-avg) } / (group.size()-1))
                                break
                            case AggregationType.LAST: value = group.last(); break
                            default: throw new AssertionError("unexpected aggregate")
                        }
                        reference.add([start: start, value: value])
                    }
                }
                assert actual.size() == reference.size()
                actual.eachWithIndex { row, i ->
                    assert row.start == reference[i].start
                    assert Math.abs(row.value - reference[i].value) < 1e-12
                }
                captures.add([width: width, mode: mode.name(), buckets: actual])
            }
        }

        then:
        captures.size() == 14

        and:
        def file = System.getenv("FERRITE_PAGES_RECEIPT")
        if (file) {
            def source = System.getenv("FERRITE_PAGES_SOURCE")
            assert source ==~ /[0-9a-f]{40}/
            new File(file).text = JsonOutput.prettyPrint(JsonOutput.toJson([
                schema: "ferrite-rollups-v2", source: source,
                samples: samples.collect { [timestamp: it[0], value: it[1]] },
                cases: captures])) + "\n"
        }

        cleanup:
        engine?.close()
        dir?.toFile()?.deleteDir()
    }
}

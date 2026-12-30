import org.ferrite.query.AggregationType
import org.ferrite.query.WindowSummary

// Local finite numeric vectors only; no storage, server, credentials or I/O
// beyond stdin/stdout. Emit exact binary64 bit encodings for replay.
def summarize = { List<String> fields ->
    if (fields.isEmpty() || fields.size() > 257) throw new IllegalArgumentException("expected MODE and at most 256 finite values")
    def kind = AggregationType.valueOf(fields[0])
    def summary = new WindowSummary(kind)
    fields.drop(1).each { token ->
        double value = Double.parseDouble(token)
        if (!Double.isFinite(value)) throw new IllegalArgumentException("nonfinite input")
        summary.add(value)
    }
    String.format(Locale.ROOT, "%016x", Double.doubleToRawLongBits(summary.result()))
}
try {
    if (args.length == 1 && args[0] == "--batch") {
        int lines = 0
        System.in.newReader("UTF-8").eachLine { line ->
            if (++lines > 512) throw new IllegalArgumentException("at most 512 vectors per batch")
            def fields = line.trim() ? line.trim().split(/\s+/).toList() : []
            println summarize(fields)
        }
    } else {
        println summarize(args.toList())
    }
} catch (IllegalArgumentException ex) {
    System.err.println("finite-stats: " + ex.message)
    System.exit(2)
}

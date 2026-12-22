package ru.lanmeter.server.telemetry;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.time.Instant;

/** Известные наблюдения имеют равный вес; временной ряд не восстанавливается. */
public final class AnalysisSummary {
    public record Metric(
            BigDecimal mean,
            long knownCount,
            long unknownCount,
            String status,
            String firstReceivedAt,
            String lastReceivedAt) {}

    public record Result(
            String nodeId,
            String from,
            String to,
            String generatedAt,
            boolean complete,
            long totalMeasurements,
            String firstReceivedAt,
            String lastReceivedAt,
            long gapCount,
            BigDecimal maxGapSeconds,
            long gapThresholdSeconds,
            Metric cpu,
            Metric ramAvailable) {}

    private static final class Accumulator {
        BigDecimal sum = BigDecimal.ZERO;
        long count;
        Instant first;
        Instant last;

        void add(Instant at, BigDecimal value) {
            if (value == null) return;
            sum = sum.add(value);
            count++;
            if (first == null) first = at;
            last = at;
        }

        Metric finish(long total) {
            return new Metric(
                    count == 0
                            ? null
                            : sum.divide(BigDecimal.valueOf(count), MathContext.DECIMAL128),
                    count,
                    total - count,
                    count == 0
                            ? "unavailable"
                            : count < total ? "partial" : count == 1 ? "single" : "observed",
                    stamp(first),
                    stamp(last));
        }
    }

    private final Accumulator cpu = new Accumulator();
    private final Accumulator ram = new Accumulator();
    private final long gapThresholdSeconds;
    private long count;
    private long gaps;
    private long maxGapMillis;
    private Instant first;
    private Instant last;

    public AnalysisSummary(long gapThresholdSeconds) {
        this.gapThresholdSeconds = gapThresholdSeconds;
    }

    public void add(Instant at, BigDecimal cpuValue, Long ramAvailable) {
        if (last != null) {
            long millis = Duration.between(last, at).toMillis();
            maxGapMillis = Math.max(maxGapMillis, millis);
            if (millis > gapThresholdSeconds * 1000) gaps++;
        }
        if (first == null) first = at;
        last = at;
        count++;
        cpu.add(at, cpuValue);
        ram.add(at, ramAvailable == null ? null : BigDecimal.valueOf(ramAvailable));
    }

    private static String stamp(Instant at) {
        return at == null ? null : Contract.format(at);
    }

    public Result finish(String nodeId, Instant from, Instant to, Instant generatedAt) {
        return new Result(
                nodeId,
                Contract.format(from),
                Contract.format(to),
                Contract.format(generatedAt),
                true,
                count,
                stamp(first),
                stamp(last),
                gaps,
                BigDecimal.valueOf(maxGapMillis, 3),
                gapThresholdSeconds,
                cpu.finish(count),
                ram.finish(count));
    }
}

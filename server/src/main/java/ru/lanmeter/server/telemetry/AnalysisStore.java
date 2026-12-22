package ru.lanmeter.server.telemetry;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Objects;

/** Полное окно читается одним снимком БД независимо от ограничения графиков. */
@Component
public final class AnalysisStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate read;
    private final Clock clock;
    private final long gapSeconds;

    public AnalysisStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactions,
            Schema schema,
            Clock clock,
            @Value("${lanmeter.stale-after-seconds}") long gapSeconds) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.gapSeconds = gapSeconds;
        read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
    }

    private void validate(String id, Instant from, Instant to) {
        if (!from.isBefore(to) || Duration.between(from, to).compareTo(Duration.ofHours(24)) > 0)
            throw ApiException.bad("Анализ/CSV: from < to, окно <=24h");
        if (jdbc.queryForObject("SELECT COUNT(*) FROM nodes WHERE node_id=?", Integer.class, id)
                == 0) throw ApiException.missing();
    }

    private static Instant at(ResultSet row, String name) throws SQLException {
        return row.getObject(name, OffsetDateTime.class).toInstant();
    }

    private void rows(String sql, String id, Instant from, Instant to, RowCallbackHandler handler) {
        jdbc.query(
                connection -> {
                    var statement = connection.prepareStatement(sql);
                    statement.setFetchSize(1000);
                    statement.setString(1, id);
                    statement.setObject(2, from.atOffset(ZoneOffset.UTC));
                    statement.setObject(3, to.atOffset(ZoneOffset.UTC));
                    return statement;
                },
                handler);
    }

    public AnalysisSummary.Result analyze(String id, Instant from, Instant to) {
        return Objects.requireNonNull(
                read.execute(
                        tx -> {
                            validate(id, from, to);
                            Instant generated = clock.instant();
                            var summary = new AnalysisSummary(gapSeconds);
                            rows(
                                    "SELECT received_at,cpu_usage,ram_available FROM measurements"
                                        + " WHERE node_id=? AND received_at>=? AND received_at<?"
                                        + " ORDER BY received_at,measurement_id",
                                    id,
                                    from,
                                    to,
                                    row ->
                                            summary.add(
                                                    at(row, "received_at"),
                                                    row.getString("cpu_usage") == null
                                                            ? null
                                                            : new BigDecimal(
                                                                    row.getString("cpu_usage")),
                                                    row.getObject("ram_available", Long.class)));
                            return summary.finish(id, from, to, generated);
                        }));
    }

    public record CsvFile(Path path, long measurements, long filesystems) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            Files.deleteIfExists(path);
        }
    }

    public CsvFile export(String id, Instant from, Instant to) {
        Path path;
        try {
            path = Files.createTempFile("lansolver-history-", ".csv");
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        try {
            return Objects.requireNonNull(
                    read.execute(
                            tx -> {
                                validate(id, from, to);
                                Instant generated = clock.instant();
                                try (BufferedWriter out =
                                        Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                                    out.write('\ufeff');
                                    HistoryCsv.row(out, (Object[]) HistoryCsv.HEADER);
                                    long[] counts = {0, 0};
                                    String[] previous = {null};
                                    rows(
                                            """
                                            SELECT m.*, f.mount_point, f.device, f.fs_type,
                                                f.total_bytes, f.free_bytes, f.available_bytes
                                            FROM measurements m LEFT JOIN filesystem_measurements f
                                            ON f.node_id=m.node_id AND f.measurement_id=m.measurement_id
                                            WHERE m.node_id=? AND m.received_at>=? AND m.received_at<?
                                            ORDER BY m.received_at,m.measurement_id,f.ordinal
                                            """,
                                            id,
                                            from,
                                            to,
                                            row -> {
                                                try {
                                                    String
                                                            measurementId =
                                                                    row.getString("measurement_id"),
                                                            mount = row.getString("mount_point");
                                                    String
                                                            received =
                                                                    Contract.format(
                                                                            at(row, "received_at")),
                                                            measured =
                                                                    Contract.format(
                                                                            at(row, "measured_at"));
                                                    if (!measurementId.equals(previous[0])) {
                                                        HistoryCsv.row(
                                                                out,
                                                                "measurement",
                                                                id,
                                                                measurementId,
                                                                received,
                                                                measured,
                                                                row.getString("cpu_usage"),
                                                                row.getInt("sample_duration_ms"),
                                                                row.getObject("ram_total"),
                                                                row.getObject("ram_available"),
                                                                row.getObject("ram_free"),
                                                                !row.getBoolean("filesystems_known")
                                                                        ? "unknown"
                                                                        : mount == null
                                                                                ? "empty"
                                                                                : "present",
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null);
                                                        previous[0] = measurementId;
                                                        counts[0]++;
                                                    }
                                                    if (mount != null) {
                                                        HistoryCsv.row(
                                                                out,
                                                                "filesystem",
                                                                id,
                                                                measurementId,
                                                                received,
                                                                measured,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                mount,
                                                                row.getString("device"),
                                                                row.getString("fs_type"),
                                                                row.getObject("total_bytes"),
                                                                row.getObject("free_bytes"),
                                                                row.getObject("available_bytes"),
                                                                null,
                                                                null,
                                                                null,
                                                                null,
                                                                null);
                                                        counts[1]++;
                                                    }
                                                } catch (IOException error) {
                                                    throw new UncheckedIOException(error);
                                                }
                                            });
                                    HistoryCsv.row(
                                            out,
                                            "summary",
                                            id,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            Contract.format(from),
                                            Contract.format(to),
                                            Contract.format(generated),
                                            counts[0],
                                            counts[1]);
                                    return new CsvFile(path, counts[0], counts[1]);
                                } catch (IOException error) {
                                    throw new UncheckedIOException(error);
                                }
                            }));
        } catch (RuntimeException error) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
    }
}

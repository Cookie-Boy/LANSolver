package ru.lanmeter.server.telemetry;

import static ru.lanmeter.server.telemetry.Model.*;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/**
 * Один владелец embedded H2; запись и очистка сериализованы на протяжении всей транзакции. Чтения
 * используют REPEATABLE_READ, чтобы очистка не отделяла снимок от его файловых систем.
 */
@Component
public final class TelemetryStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate write;
    private final TransactionTemplate read;
    private final Clock clock;
    private final long staleSeconds;
    private final long retentionDays;

    public TelemetryStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactions,
            Schema schema,
            Clock clock,
            @Value("${lanmeter.stale-after-seconds}") long staleSeconds,
            @Value("${lanmeter.retention-days}") long retentionDays) {
        if (staleSeconds < 1
                || staleSeconds > 31536000
                || retentionDays < 1
                || retentionDays > 36500)
            throw new IllegalArgumentException(
                    "Invalid LANmeter stale-after-seconds/retention-days");
        this.jdbc = jdbc;
        this.clock = clock;
        this.staleSeconds = staleSeconds;
        this.retentionDays = retentionDays;
        write = new TransactionTemplate(transactions);
        read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private static OffsetDateTime sqlTime(String s) {
        return Contract.time(s).atOffset(ZoneOffset.UTC);
    }

    private static String time(ResultSet rs, String column) throws SQLException {
        return Contract.format(rs.getObject(column, OffsetDateTime.class).toInstant());
    }

    private NodeState state(ResultSet rs, Instant evaluated) throws SQLException {
        String id = rs.getString("node_id");
        var latest =
                jdbc
                        .query(
                                "SELECT * FROM measurements WHERE node_id=? ORDER BY received_at"
                                        + " DESC,measurement_id DESC LIMIT 1",
                                (r, n) -> stored(r),
                                id)
                        .stream()
                        .findFirst()
                        .orElse(null);
        String received = latest == null ? null : latest.receivedAt();
        String freshness =
                received == null
                        ? "no_data"
                        : (Duration.between(Contract.time(received), evaluated)
                                                .compareTo(Duration.ofSeconds(staleSeconds))
                                        <= 0
                                ? "fresh"
                                : "stale");
        return new NodeState(
                id,
                new NodeInfo(
                        rs.getString("hostname"),
                        rs.getString("os"),
                        rs.getString("os_version"),
                        rs.getString("architecture"),
                        rs.getObject("logical_cpu_count", Integer.class),
                        rs.getString("collector_version")),
                time(rs, "registered_at"),
                rs.getString("last_source_address"),
                received,
                freshness,
                latest);
    }

    private NodeState node(String id, Instant evaluated) {
        return jdbc
                .query("SELECT * FROM nodes WHERE node_id=?", (r, n) -> state(r, evaluated), id)
                .stream()
                .findFirst()
                .orElseThrow(ApiException::missing);
    }

    private StoredMeasurement stored(ResultSet rs) throws SQLException {
        String id = rs.getString("node_id"), measurementId = rs.getString("measurement_id");
        List<Filesystem> filesystems = null;
        if (rs.getBoolean("filesystems_known")) {
            filesystems =
                    jdbc.query(
                            "SELECT * FROM filesystem_measurements WHERE node_id=? AND"
                                    + " measurement_id=? ORDER BY ordinal",
                            (f, n) ->
                                    new Filesystem(
                                            f.getString("mount_point"),
                                            f.getString("device"),
                                            f.getString("fs_type"),
                                            f.getObject("total_bytes", Long.class),
                                            f.getObject("free_bytes", Long.class),
                                            f.getObject("available_bytes", Long.class)),
                            id,
                            measurementId);
        }
        String usage = rs.getString("cpu_usage");
        Measurement m =
                new Measurement(
                        measurementId,
                        time(rs, "measured_at"),
                        new Cpu(
                                usage == null ? null : new BigDecimal(usage),
                                rs.getInt("sample_duration_ms")),
                        new Memory(
                                rs.getObject("ram_total", Long.class),
                                rs.getObject("ram_available", Long.class),
                                rs.getObject("ram_free", Long.class)),
                        filesystems);
        return new StoredMeasurement(time(rs, "received_at"), m);
    }

    public synchronized NodeDetail put(String id, NodeInfo info, String source) {
        return Objects.requireNonNull(
                write.execute(
                        tx -> {
                            Instant evaluated = now();
                            int changed =
                                    jdbc.update(
                                            "UPDATE nodes SET"
                                                + " hostname=?,os=?,os_version=?,architecture=?,"
                                                + "logical_cpu_count=?,collector_version=?,last_source_address=?"
                                                + " WHERE node_id=?",
                                            info.hostname(),
                                            info.os(),
                                            info.osVersion(),
                                            info.architecture(),
                                            info.logicalCpuCount(),
                                            info.collectorVersion(),
                                            source,
                                            id);
                            if (changed == 0)
                                jdbc.update(
                                        "INSERT INTO nodes VALUES(?,?,?,?,?,?,?,?,?)",
                                        id,
                                        info.hostname(),
                                        info.os(),
                                        info.osVersion(),
                                        info.architecture(),
                                        info.logicalCpuCount(),
                                        info.collectorVersion(),
                                        evaluated.atOffset(ZoneOffset.UTC),
                                        source);
                            return new NodeDetail(
                                    Contract.format(evaluated), staleSeconds, node(id, evaluated));
                        }));
    }

    public synchronized Accepted post(String id, Measurement measurement, String source) {
        return Objects.requireNonNull(
                write.execute(
                        tx -> {
                            if (jdbc.queryForObject(
                                            "SELECT COUNT(*) FROM nodes WHERE node_id=?",
                                            Integer.class,
                                            id)
                                    == 0) throw ApiException.missing();
                            var existing =
                                    jdbc.query(
                                            "SELECT * FROM measurements WHERE node_id=? AND"
                                                    + " measurement_id=?",
                                            (r, n) -> stored(r),
                                            id,
                                            measurement.measurementId());
                            if (!existing.isEmpty()) {
                                StoredMeasurement previous = existing.getFirst();
                                if (!previous.measurement().equals(measurement))
                                    throw new ApiException(
                                            409,
                                            "MEASUREMENT_CONFLICT",
                                            "measurementId уже занят другим содержимым");
                                jdbc.update(
                                        "UPDATE nodes SET last_source_address=? WHERE node_id=?",
                                        source,
                                        id);
                                return new Accepted(
                                        false,
                                        new Receipt(
                                                measurement.measurementId(),
                                                previous.receivedAt()));
                            }
                            String received = Contract.format(now());
                            jdbc.update(
                                    "INSERT INTO measurements VALUES(?,?,?,?,?,?,?,?,?,?)",
                                    id,
                                    measurement.measurementId(),
                                    sqlTime(measurement.measuredAt()),
                                    sqlTime(received),
                                    measurement.cpu().usagePercent() == null
                                            ? null
                                            : measurement.cpu().usagePercent().toString(),
                                    measurement.cpu().sampleDurationMs(),
                                    measurement.memory().totalBytes(),
                                    measurement.memory().availableBytes(),
                                    measurement.memory().freeBytes(),
                                    measurement.filesystems() != null);
                            if (measurement.filesystems() != null) {
                                int ordinal = 0;
                                for (Filesystem f : measurement.filesystems())
                                    jdbc.update(
                                            "INSERT INTO filesystem_measurements"
                                                    + " VALUES(?,?,?,?,?,?,?,?,?)",
                                            id,
                                            measurement.measurementId(),
                                            f.mountPoint(),
                                            ordinal++,
                                            f.device(),
                                            f.fsType(),
                                            f.totalBytes(),
                                            f.freeBytes(),
                                            f.availableBytes());
                            }
                            jdbc.update(
                                    "UPDATE nodes SET last_source_address=? WHERE node_id=?",
                                    source,
                                    id);
                            return new Accepted(
                                    true, new Receipt(measurement.measurementId(), received));
                        }));
    }

    public NodeDetail get(String id) {
        return Objects.requireNonNull(
                read.execute(
                        tx -> {
                            Instant evaluated = now();
                            return new NodeDetail(
                                    Contract.format(evaluated), staleSeconds, node(id, evaluated));
                        }));
    }

    public NodeList list() {
        return Objects.requireNonNull(
                read.execute(
                        tx -> {
                            Instant evaluated = now();
                            return new NodeList(
                                    Contract.format(evaluated),
                                    staleSeconds,
                                    jdbc.query(
                                            "SELECT * FROM nodes ORDER BY node_id",
                                            (r, n) -> state(r, evaluated)));
                        }));
    }

    public History history(String id, Instant from, Instant to, int limit, String cursor) {
        if (!from.isBefore(to)
                || Duration.between(from, to).compareTo(Duration.ofHours(24)) > 0
                || limit < 1
                || limit > 1000)
            throw ApiException.bad("История: from < to, окно <=24h, limit 1–1000");
        return Objects.requireNonNull(
                read.execute(
                        tx -> {
                            if (jdbc.queryForObject(
                                            "SELECT COUNT(*) FROM nodes WHERE node_id=?",
                                            Integer.class,
                                            id)
                                    == 0) throw ApiException.missing();
                            List<Object> parameters =
                                    new ArrayList<>(
                                            List.of(
                                                    id,
                                                    from.atOffset(ZoneOffset.UTC),
                                                    to.atOffset(ZoneOffset.UTC)));
                            String after = "";
                            if (cursor != null) {
                                String[] fields = decode(cursor);
                                if (!fields[0].equals("1")
                                        || !fields[1].equals(id)
                                        || !fields[2].equals(Contract.format(from))
                                        || !fields[3].equals(Contract.format(to))
                                        || !fields[4].equals(Integer.toString(limit)))
                                    throw ApiException.bad(
                                            "Cursor не соответствует параметрам истории");
                                Instant anchor = Contract.time(fields[5]);
                                String measurementId = Contract.uuid(fields[6]);
                                if (anchor.isBefore(from)
                                        || !anchor.isBefore(to)
                                        || jdbc.queryForObject(
                                                        "SELECT COUNT(*) FROM measurements WHERE"
                                                            + " node_id=? AND measurement_id=? AND"
                                                            + " received_at=?",
                                                        Integer.class,
                                                        id,
                                                        measurementId,
                                                        anchor.atOffset(ZoneOffset.UTC))
                                                != 1)
                                    throw ApiException.bad("Cursor устарел или повреждён");
                                after =
                                        " AND (received_at>? OR (received_at=? AND"
                                                + " measurement_id>?))";
                                parameters.add(anchor.atOffset(ZoneOffset.UTC));
                                parameters.add(anchor.atOffset(ZoneOffset.UTC));
                                parameters.add(measurementId);
                            }
                            parameters.add(limit + 1);
                            var items =
                                    jdbc.query(
                                            "SELECT * FROM measurements WHERE node_id=? AND"
                                                    + " received_at>=? AND received_at<?"
                                                    + after
                                                    + " ORDER BY received_at,measurement_id LIMIT"
                                                    + " ?",
                                            (r, n) -> stored(r),
                                            parameters.toArray());
                            boolean more = items.size() > limit;
                            List<StoredMeasurement> page =
                                    more
                                            ? List.copyOf(items.subList(0, limit))
                                            : List.copyOf(items);
                            String next = more ? encode(id, from, to, limit, page.getLast()) : null;
                            return new History(id, page, next);
                        }));
    }

    private static String encode(
            String id, Instant from, Instant to, int limit, StoredMeasurement last) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(
                        String.join(
                                        "\n",
                                        "1",
                                        id,
                                        Contract.format(from),
                                        Contract.format(to),
                                        Integer.toString(limit),
                                        last.receivedAt(),
                                        last.measurement().measurementId())
                                .getBytes(StandardCharsets.UTF_8));
    }

    private static String[] decode(String cursor) {
        if (cursor.isEmpty() || cursor.length() > 2048)
            throw ApiException.bad("Неверная длина cursor");
        try {
            String[] fields =
                    new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8)
                            .split("\n", -1);
            if (fields.length != 7) throw ApiException.bad("Неверный cursor");
            return fields;
        } catch (IllegalArgumentException e) {
            throw ApiException.bad("Неверный cursor");
        }
    }

    public synchronized int cleanup() {
        return Objects.requireNonNull(
                write.execute(
                        tx ->
                                jdbc.update(
                                        """
                                        DELETE FROM measurements m
                                        WHERE m.received_at < ? AND EXISTS (
                                            SELECT 1 FROM measurements newer
                                            WHERE newer.node_id = m.node_id
                                                AND (
                                                    newer.received_at > m.received_at
                                                    OR (
                                                        newer.received_at = m.received_at
                                                        AND newer.measurement_id > m.measurement_id
                                                    )
                                                )
                                        )
                                        """,
                                        now().minus(Duration.ofDays(retentionDays))
                                                .atOffset(ZoneOffset.UTC))));
    }
}

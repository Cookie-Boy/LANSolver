package ru.lanmeter.server.tasks;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

/** Проверка наблюдений; вызывается внутри транзакции выдачи, не резервирует память ОС. */
@Component
public final class TaskResources {
    private final JdbcTemplate jdbc;
    private final long staleSeconds;
    private final long minimumAvailableBytes;

    public TaskResources(
            JdbcTemplate jdbc,
            @Value("${lanmeter.stale-after-seconds}") long staleSeconds,
            @Value("${lansolver.tasks.min-available-bytes:134217728}") long minimumAvailableBytes) {
        if (minimumAvailableBytes < 1 || minimumAvailableBytes > 9007199254740991L)
            throw new IllegalArgumentException("Invalid tasks.min-available-bytes");
        this.jdbc = jdbc;
        this.staleSeconds = staleSeconds;
        this.minimumAvailableBytes = minimumAvailableBytes;
    }

    public String reason(String node, OffsetDateTime at) {
        String reason =
                jdbc
                        .query(
                                "SELECT received_at,ram_available FROM measurements WHERE node_id=?"
                                    + " ORDER BY received_at DESC,measurement_id DESC LIMIT 1",
                                (r, n) -> {
                                    if (at.isAfter(
                                            r.getObject("received_at", OffsetDateTime.class)
                                                    .plusSeconds(staleSeconds)))
                                        return "METRICS_STALE";
                                    Long available = r.getObject("ram_available", Long.class);
                                    if (available == null) return "RAM_UNKNOWN";
                                    return available < minimumAvailableBytes
                                            ? "RAM_INSUFFICIENT"
                                            : "";
                                },
                                node)
                        .stream()
                        .findFirst()
                        .orElse("METRICS_MISSING");
        return reason.isEmpty() ? null : reason;
    }
}

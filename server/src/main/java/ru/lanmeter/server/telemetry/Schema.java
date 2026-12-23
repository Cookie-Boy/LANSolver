package ru.lanmeter.server.telemetry;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

/** H2 фиксирует DDL автоматически; идемпотентные миграции допускают повтор после прерывания. */
@Component
public final class Schema {
    public Schema(DataSource source, JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE IF NOT EXISTS schema_version (version INT PRIMARY KEY)");
        Integer version =
                jdbc.queryForObject(
                        "SELECT COALESCE(MAX(version),0) FROM schema_version", Integer.class);
        if (version == null || version < 0 || version > 3)
            throw new IllegalStateException("Unsupported LANSolver database version: " + version);
        for (int next = version + 1; next <= 3; next++) {
            new ResourceDatabasePopulator(new ClassPathResource("db/V" + next + ".sql"))
                    .execute(source);
            jdbc.update("INSERT INTO schema_version(version) VALUES(?)", next);
        }
    }
}

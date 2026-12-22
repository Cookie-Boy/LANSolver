package ru.lanmeter.server.telemetry;

import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;

/** H2 фиксирует DDL автоматически; идемпотентная V1 допускает повтор после прерывания. */
@Component
public final class Schema {
    public Schema(DataSource source, JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE IF NOT EXISTS schema_version (version INT PRIMARY KEY)");
        Integer version =
                jdbc.queryForObject(
                        "SELECT COALESCE(MAX(version),0) FROM schema_version", Integer.class);
        if (version == null || version < 0 || version > 1)
            throw new IllegalStateException("Unsupported LANmeter database version: " + version);
        if (version == 0) {
            new ResourceDatabasePopulator(new ClassPathResource("db/V1.sql")).execute(source);
            jdbc.update("INSERT INTO schema_version(version) VALUES(1)");
        }
    }
}

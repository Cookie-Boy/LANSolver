package ru.lanmeter.server;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import ru.lanmeter.server.telemetry.Model.NodeInfo;
import ru.lanmeter.server.telemetry.Schema;
import ru.lanmeter.server.telemetry.TelemetryStore;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

class SchemaTest {
    @Test
    void resumesInterruptedMigrationsAndRefusesFutureSchemaWithoutDataLoss() {
        var source =
                new DriverManagerDataSource(
                        "jdbc:h2:mem:schema_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(source);
        var schema = new Schema(source, jdbc);
        var store =
                new TelemetryStore(
                        jdbc,
                        new DataSourceTransactionManager(source),
                        schema,
                        Clock.fixed(Instant.parse("2026-12-18T03:00:00Z"), ZoneOffset.UTC),
                        30,
                        7);
        String id = UUID.randomUUID().toString();
        var first =
                store.put(
                        id,
                        new NodeInfo("node", "linux", null, "amd64", null, "test"),
                        "127.0.0.1");
        // H2 фиксирует DDL автоматически: повтор после сбоя до записи версии должен сохранить
        // таблицы.
        jdbc.update("DELETE FROM schema_version");
        new Schema(source, jdbc);
        assertEquals(first, store.get(id));
        assertEquals(
                2, jdbc.queryForObject("SELECT MAX(version) FROM schema_version", Integer.class));
        jdbc.update("INSERT INTO schema_version VALUES(3)");
        assertThrows(IllegalStateException.class, () -> new Schema(source, jdbc));
        assertEquals(first, store.get(id));
        jdbc.execute("SHUTDOWN");
    }
}

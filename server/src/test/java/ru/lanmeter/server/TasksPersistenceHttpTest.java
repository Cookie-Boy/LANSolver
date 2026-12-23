package ru.lanmeter.server;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

class TasksPersistenceHttpTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @TempDir Path temp;

    private ServletWebServerApplicationContext start(String url) {
        return (ServletWebServerApplicationContext)
                new SpringApplicationBuilder(LanmeterApplication.class)
                        .run(
                                "--server.address=127.0.0.1",
                                "--server.port=0",
                                "--spring.datasource.url=" + url,
                                "--lanmeter.cleanup-interval-ms=86400000");
    }

    private JsonNode send(
            ServletWebServerApplicationContext app,
            String method,
            String path,
            String body,
            int status)
            throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    "http://127.0.0.1:"
                                                            + app.getWebServer().getPort()
                                                            + "/api/v1"
                                                            + path))
                                    .header("Content-Type", "application/json")
                                    .method(
                                            method,
                                            body == null
                                                    ? HttpRequest.BodyPublishers.noBody()
                                                    : HttpRequest.BodyPublishers.ofString(body))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            assertEquals(status, response.statusCode(), response.body());
            return JSON.readTree(response.body());
        }
    }

    private String fixture(String name) throws Exception {
        return Files.readString(Path.of("../docs/examples/" + name + ".json"));
    }

    private String create(String node) {
        return "{\"moduleId\":\"pi-midpoint\",\"moduleVersion\":\"1\",\"steps\":1,\"parts\":1,\"maxWorkers\":1,\"nodeIds\":[\""
                + node
                + "\"]}";
    }

    private String registration() {
        return "{\"instanceId\":\""
                + UUID.randomUUID()
                + "\",\"workerVersion\":\"test\",\"moduleId\":\"pi-midpoint\",\"moduleVersion\":\"1\"}";
    }

    @Test
    void emptyFileDatabaseSurvivesRestartWithTelemetryAndCompletedAndFailedJobs() throws Exception {
        String url = "jdbc:h2:file:" + temp.resolve("practice");
        String node = UUID.randomUUID().toString(),
                session,
                assignment,
                unfinished,
                finishedId,
                failedId;
        JsonNode receipt, finished, failed;
        try (var app = start(url)) {
            send(app, "PUT", "/nodes/" + node, fixture("node-info"), 200);
            receipt =
                    send(
                            app,
                            "POST",
                            "/nodes/" + node + "/measurements",
                            fixture("measurement-linux"),
                            201);
            session =
                    send(app, "PUT", "/workers/" + node, registration(), 200)
                            .get("sessionId")
                            .asString();
            finishedId = send(app, "POST", "/jobs", create(node), 201).get("jobId").asString();
            assignment =
                    send(
                                    app,
                                    "POST",
                                    "/workers/" + node + "/claim",
                                    "{\"sessionId\":\"" + session + "\"}",
                                    200)
                            .get("assignmentId")
                            .asString();
            double sum =
                    ru.lansolver.numerics.PiIntegral.compute(
                                    new ru.lansolver.numerics.PiIntegral.Range(1, 0, 0, 1))
                            .sum();
            send(
                    app,
                    "PUT",
                    "/assignments/" + assignment + "/result",
                    "{\"nodeId\":\""
                            + node
                            + "\",\"sessionId\":\""
                            + session
                            + "\",\"status\":\"SUCCEEDED\",\"sum\":"
                            + sum
                            + ",\"elapsedMs\":0}",
                    200);
            finished = send(app, "GET", "/jobs/" + finishedId, null, 200);
            assertEquals(3.2, finished.get("result").asDouble());
            failedId = send(app, "POST", "/jobs", create(node), 201).get("jobId").asString();
            assignment =
                    send(
                                    app,
                                    "POST",
                                    "/workers/" + node + "/claim",
                                    "{\"sessionId\":\"" + session + "\"}",
                                    200)
                            .get("assignmentId")
                            .asString();
            send(
                    app,
                    "PUT",
                    "/assignments/" + assignment + "/result",
                    "{\"nodeId\":\""
                            + node
                            + "\",\"sessionId\":\""
                            + session
                            + "\",\"status\":\"FAILED\",\"elapsedMs\":0,\"error\":{\"code\":\"COMPUTATION_FAILED\",\"message\":\"stored"
                            + " failure\"}}",
                    200);
            failed = send(app, "GET", "/jobs/" + failedId, null, 200);
            unfinished = send(app, "POST", "/jobs", create(node), 201).get("jobId").asString();
            assignment =
                    send(
                                    app,
                                    "POST",
                                    "/workers/" + node + "/claim",
                                    "{\"sessionId\":\"" + session + "\"}",
                                    200)
                            .get("assignmentId")
                            .asString();
        }
        // Предыдущая файловая схема V2 с настоящими сохранёнными результатами и активным слотом.
        var previousJdbc = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        previousJdbc.execute("DROP INDEX jobs_deadline");
        previousJdbc.execute("DROP INDEX assignments_deadline");
        previousJdbc.execute("ALTER TABLE jobs DROP COLUMN deadline_at");
        previousJdbc.execute("ALTER TABLE assignments DROP COLUMN deadline_at");
        previousJdbc.update("DELETE FROM schema_version WHERE version=3");
        previousJdbc.execute("SHUTDOWN");
        JsonNode interrupted;
        try (var app = start(url)) {
            assertEquals(finished, send(app, "GET", "/jobs/" + finishedId, null, 200));
            assertEquals(failed, send(app, "GET", "/jobs/" + failedId, null, 200));
            var latest = send(app, "GET", "/nodes/" + node, null, 200).get("node").get("latest");
            assertEquals(receipt.get("receivedAt"), latest.get("receivedAt"));
            assertEquals(JSON.readTree(fixture("measurement-linux")), latest.get("measurement"));
            assertEquals(
                    "SESSION_STALE",
                    send(
                                    app,
                                    "POST",
                                    "/workers/" + node + "/claim",
                                    "{\"sessionId\":\"" + session + "\"}",
                                    409)
                            .get("code")
                            .asString());
            assertEquals(
                    "SESSION_STALE",
                    send(
                                    app,
                                    "PUT",
                                    "/assignments/" + assignment + "/result",
                                    "{\"nodeId\":\""
                                            + node
                                            + "\",\"sessionId\":\""
                                            + session
                                            + "\",\"status\":\"SUCCEEDED\",\"sum\":3.2,\"elapsedMs\":0}",
                                    409)
                            .get("code")
                            .asString());
            var newWorker = send(app, "PUT", "/workers/" + node, registration(), 200);
            assertNotEquals(session, newWorker.get("sessionId").asString());
            interrupted = send(app, "GET", "/jobs/" + unfinished, null, 200);
            assertEquals("FAILED", interrupted.get("status").asString());
            assertEquals("SERVER_RESTARTED", interrupted.get("error").get("code").asString());
        }
        try (var app = start(url)) {
            assertEquals(interrupted, send(app, "GET", "/jobs/" + unfinished, null, 200));
            assertEquals(finished, send(app, "GET", "/jobs/" + finishedId, null, 200));
        }
    }

    @Test
    void migratesV1FileAndResumesInterruptedV2WithoutLosingMeasurements() throws Exception {
        String url = "jdbc:h2:file:" + temp.resolve("v1");
        String node = UUID.randomUUID().toString();
        var source = new DriverManagerDataSource(url, "sa", "");
        var jdbc = new JdbcTemplate(source);
        new ResourceDatabasePopulator(new ClassPathResource("db/V1.sql")).execute(source);
        jdbc.execute("CREATE TABLE schema_version(version INT PRIMARY KEY)");
        jdbc.update("INSERT INTO schema_version VALUES(1)");
        jdbc.update(
                "INSERT INTO nodes VALUES(?,'v1-node','linux',NULL,'amd64',2,'v1',TIMESTAMP WITH"
                        + " TIME ZONE '2026-12-22 09:00:00Z','127.0.0.1')",
                node);
        jdbc.update(
                "INSERT INTO measurements VALUES(?,?,TIMESTAMP WITH TIME ZONE '2026-12-22"
                        + " 09:00:00Z',TIMESTAMP WITH TIME ZONE '2026-12-22"
                        + " 09:00:00Z','25',1000,1000,500,200,TRUE)",
                node,
                UUID.randomUUID().toString());
        jdbc.execute("SHUTDOWN");
        JsonNode before;
        try (var app = start(url)) {
            before = send(app, "GET", "/nodes/" + node, null, 200).get("node");
            assertEquals("v1-node", before.get("info").get("hostname").asString());
            assertEquals(
                    25,
                    before.get("latest").get("measurement").get("cpu").get("usagePercent").asInt());
            send(app, "POST", "/jobs", create(node), 201);
        }
        // Имитация остановки после DDL V2, до записи её номера. DDL повторяется без удаления
        // данных.
        jdbc.update("DELETE FROM schema_version WHERE version>=2");
        jdbc.execute("SHUTDOWN");
        try (var app = start(url)) {
            assertEquals(before, send(app, "GET", "/nodes/" + node, null, 200).get("node"));
            var restored = send(app, "GET", "/jobs", null, 200).get("items");
            assertEquals(1, restored.size());
            assertEquals("FAILED", restored.get(0).get("status").asString());
            assertEquals("SERVER_RESTARTED", restored.get(0).get("error").get("code").asString());
            send(app, "PUT", "/workers/" + node, registration(), 200);
        }
    }
}

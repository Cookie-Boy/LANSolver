package ru.lanmeter.server;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:jobs;DB_CLOSE_DELAY=-1",
            "lanmeter.cleanup-interval-ms=86400000"
        })
class JobsHttpTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @LocalServerPort int port;

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Autowired TelemetryHttpTest.MutableClock clock;

    @org.springframework.boot.test.context.TestConfiguration
    static class TimeConfig {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        TelemetryHttpTest.MutableClock testClock() {
            return new TelemetryHttpTest.MutableClock();
        }
    }

    @org.junit.jupiter.api.BeforeEach
    void resetClock() {
        jdbc.update("DELETE FROM assignments");
        jdbc.update("DELETE FROM subtasks");
        jdbc.update("DELETE FROM job_nodes");
        jdbc.update("DELETE FROM jobs");
        jdbc.update("DELETE FROM workers");
        clock.at = java.time.Instant.parse("2026-12-23T09:00:00Z");
    }

    @org.junit.jupiter.api.BeforeAll
    static void resetLog() throws Exception {
        Files.deleteIfExists(Path.of("build/task-http-responses.jsonl"));
    }

    private static synchronized void log(String method, String path, HttpResponse<String> response)
            throws Exception {
        if (response.statusCode() == 204) return;
        String schema =
                response.statusCode() >= 400
                        ? "TaskError"
                        : path.endsWith("/measurements")
                                ? "Receipt"
                                : path.startsWith("/nodes/")
                                        ? "NodeDetail"
                                        : path.startsWith("/modules")
                                                ? "TaskModuleList"
                                                : path.equals("/jobs") && method.equals("POST")
                                                                || path.startsWith("/jobs/")
                                                        ? "TaskJob"
                                                        : path.startsWith("/jobs")
                                                                ? "TaskJobList"
                                                                : path.startsWith("/assignments/")
                                                                        ? "TaskReceipt"
                                                                        : path.endsWith("/claim")
                                                                                ? "TaskAssignment"
                                                                                : path.startsWith(
                                                                                                "/workers/")
                                                                                        ? "TaskWorker"
                                                                                        : "TaskWorkerList";
        var line = JSON.createObjectNode();
        line.put("schema", schema);
        line.set("body", JSON.readTree(response.body()));
        Files.writeString(
                Path.of("build/task-http-responses.jsonl"),
                line.toString() + "\n",
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.APPEND);
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response =
                    client.send(
                            HttpRequest.newBuilder(
                                            URI.create(
                                                    "http://127.0.0.1:" + port + "/api/v1" + path))
                                    .header("Content-Type", "application/json")
                                    .method(
                                            method,
                                            body == null
                                                    ? HttpRequest.BodyPublishers.noBody()
                                                    : HttpRequest.BodyPublishers.ofString(body))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
            log(method, path, response);
            return response;
        }
    }

    private JsonNode json(HttpResponse<String> response, int status) {
        assertEquals(status, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private String rawNode() throws Exception {
        String id = UUID.randomUUID().toString();
        json(
                send(
                        "PUT",
                        "/nodes/" + id,
                        Files.readString(Path.of("../docs/examples/node-info.json"))),
                200);
        return id;
    }

    private String node() throws Exception {
        String node = rawNode();
        metrics(node, 134217728L);
        return node;
    }

    private String jobBody(String node, String steps, String parts) {
        return "{\"moduleId\":\"pi-midpoint\",\"moduleVersion\":\"1\",\"steps\":"
                + steps
                + ",\"parts\":"
                + parts
                + ",\"maxWorkers\":1,\"nodeIds\":[\""
                + node
                + "\"]}";
    }

    @Test
    void createsAndReadsCanonicalParts() throws Exception {
        String node = node();
        var response = send("POST", "/jobs", jobBody(node, "10", "3"));
        var job = json(response, 201);
        String id = job.get("jobId").asString();
        assertEquals("/api/v1/jobs/" + id, response.headers().firstValue("Location").orElseThrow());
        assertEquals("QUEUED", job.get("status").asString());
        assertEquals(0, job.get("completedParts").asInt());
        assertTrue(job.get("result").isNull());
        assertEquals(4, job.get("subtasks").get(0).get("endExclusive").asInt());
        assertEquals(4, job.get("subtasks").get(1).get("startInclusive").asInt());
        assertEquals(7, job.get("subtasks").get(2).get("startInclusive").asInt());
        assertEquals(job, json(send("GET", "/jobs/" + id, null), 200));
        assertEquals(1, json(send("GET", "/modules", null), 200).get("items").size());
        assertTrue(json(send("GET", "/jobs?limit=100", null), 200).get("items").size() >= 1);
    }

    private String registration(String instance) {
        return "{\"instanceId\":\""
                + instance
                + "\",\"workerVersion\":\"test-1\",\"moduleId\":\"pi-midpoint\",\"moduleVersion\":\"1\"}";
    }

    private String register(String node) throws Exception {
        return json(
                        send("PUT", "/workers/" + node, registration(UUID.randomUUID().toString())),
                        200)
                .get("sessionId")
                .asString();
    }

    private String session(String session) {
        return "{\"sessionId\":\"" + session + "\"}";
    }

    private String result(String node, String session, double sum) {
        return "{\"nodeId\":\""
                + node
                + "\",\"sessionId\":\""
                + session
                + "\",\"status\":\"SUCCEEDED\",\"sum\":"
                + sum
                + ",\"elapsedMs\":5}";
    }

    @Test
    void completesThroughAssignmentsAndKeepsExactResultReceipt() throws Exception {
        String node = node();
        var job = json(send("POST", "/jobs", jobBody(node, "1001", "3")), 201);
        String session = register(node);
        for (int i = 0; i < 3; i++) {
            var assignment =
                    json(send("POST", "/workers/" + node + "/claim", session(session)), 200);
            assertEquals(job.get("jobId"), assignment.get("jobId"));
            assertEquals(
                    assignment,
                    json(send("POST", "/workers/" + node + "/claim", session(session)), 200));
            var range =
                    new ru.lansolver.numerics.PiIntegral.Range(
                            assignment.get("steps").asInt(),
                            assignment.get("partIndex").asInt(),
                            assignment.get("startInclusive").asInt(),
                            assignment.get("endExclusive").asInt());
            double sum = ru.lansolver.numerics.PiIntegral.compute(range).sum();
            String path = "/assignments/" + assignment.get("assignmentId").asString() + "/result";
            String body = result(node, session, sum);
            var receipt = json(send("PUT", path, body), 200);
            assertEquals(receipt, json(send("PUT", path, body), 200));
            assertEquals(
                    "RESULT_CONFLICT",
                    json(send("PUT", path, result(node, session, sum + 0.001)), 409)
                            .get("code")
                            .asString());
            job = json(send("GET", "/jobs/" + job.get("jobId").asString(), null), 200);
            assertEquals(i + 1, job.get("completedParts").asInt());
        }
        assertEquals("SUCCEEDED", job.get("status").asString());
        assertEquals(
                ru.lansolver.numerics.PiIntegral.sequential(1001),
                job.get("result").asDouble(),
                1e-10);
        assertEquals(Math.PI, job.get("result").asDouble(), 1e-6);
        assertTrue(job.get("error").isNull());
        assertFalse(job.get("finishedAt").isNull());
        assertEquals(
                204, send("POST", "/workers/" + node + "/claim", session(session)).statusCode());
        var next = json(send("POST", "/jobs", jobBody(node, "1", "1")), 201);
        assertEquals(
                next.get("jobId"),
                json(send("POST", "/workers/" + node + "/claim", session(session)), 200)
                        .get("jobId"));
    }

    private String heartbeat(String session, String state, String assignment) {
        return "{\"sessionId\":\""
                + session
                + "\",\"state\":\""
                + state
                + "\",\"assignmentId\":"
                + (assignment == null ? "null" : "\"" + assignment + "\"")
                + "}";
    }

    private String code(String method, String path, String body, int status) throws Exception {
        return json(send(method, path, body), status).get("code").asString();
    }

    @Test
    void registrationSessionIdentityAndHeartbeatAreChecked() throws Exception {
        String node = node(), instance = UUID.randomUUID().toString();
        String path = "/workers/" + node;
        var first = json(send("PUT", path, registration(instance)), 200);
        assertEquals(first, json(send("PUT", path, registration(instance)), 200));
        assertEquals(
                "WORKER_ALREADY_RUNNING",
                code("PUT", path, registration(UUID.randomUUID().toString()), 409));
        assertEquals(
                "REGISTRATION_CONFLICT",
                code("PUT", path, registration(instance).replace("test-1", "test-2"), 409));
        assertEquals(
                "NODE_NOT_FOUND",
                code("PUT", "/workers/" + UUID.randomUUID(), registration(instance), 404));
        assertEquals(
                "WORKER_NOT_FOUND",
                code(
                        "POST",
                        "/workers/" + node() + "/claim",
                        session(UUID.randomUUID().toString()),
                        404));
        String session = first.get("sessionId").asString();
        assertEquals(
                "SESSION_STALE",
                code(
                        "POST",
                        path + "/heartbeat",
                        heartbeat(UUID.randomUUID().toString(), "IDLE", null),
                        409));
        clock.at = clock.at.plusSeconds(19);
        json(send("POST", path + "/heartbeat", heartbeat(session, "IDLE", null)), 200);
        clock.at = clock.at.plusSeconds(20);
        assertEquals(204, send("POST", path + "/claim", session(session)).statusCode());
        clock.at = clock.at.plusMillis(1);
        assertEquals(
                "SESSION_EXPIRED",
                code("POST", path + "/heartbeat", heartbeat(session, "IDLE", null), 409));
        var renewed = json(send("PUT", path, registration(instance)), 200);
        assertNotEquals(session, renewed.get("sessionId").asString());
        assertEquals("SESSION_STALE", code("POST", path + "/claim", session(session), 409));
        assertTrue(json(send("GET", "/workers?limit=100", null), 200).get("items").size() >= 1);
    }

    @Test
    void rejectsInvalidInputsBeforeNarrowingAndBindsResultToStoredRange() throws Exception {
        String node = node(), path = "/jobs";
        for (String steps :
                java.util.List.of(
                        "0",
                        "-1",
                        "1.5",
                        "1000000001",
                        "4294967297",
                        "1e99",
                        "true",
                        "\"10\"",
                        "null"))
            assertEquals("BAD_REQUEST", code("POST", path, jobBody(node, steps, "1"), 400));
        for (String parts : java.util.List.of("0", "4.2", "129", "11", "4294967297"))
            assertEquals("BAD_REQUEST", code("POST", path, jobBody(node, "10", parts), 400));
        assertEquals(
                "UNSUPPORTED_MODULE",
                code("POST", path, jobBody(node, "10", "1").replace("pi-midpoint", "other"), 400));
        assertEquals(
                "UNSUPPORTED_MODULE",
                code("POST", path, jobBody(node, "10", "1").replace("\"1\"", "\"2\""), 400));
        assertEquals(
                "BAD_REQUEST",
                code(
                        "POST",
                        path,
                        jobBody(node, "10", "1").replace("\"maxWorkers\":1", "\"maxWorkers\":2"),
                        400));
        assertEquals(
                "BAD_REQUEST",
                code(
                        "POST",
                        path,
                        jobBody(node, "10", "1").replace("\"parts\":1", "\"parts\":1,\"parts\":1"),
                        400));
        assertEquals(
                "BAD_REQUEST",
                code(
                        "POST",
                        path,
                        jobBody(node, "10", "1")
                                .replace("\"parts\":1", "\"unknown\":1,\"parts\":1"),
                        400));
        assertEquals("BAD_REQUEST", code("POST", path, jobBody(node, "10", "1") + "{}", 400));
        assertEquals("PAYLOAD_TOO_LARGE", code("POST", path, " ".repeat(262145), 413));
        assertEquals(
                "NODE_NOT_FOUND",
                code("POST", path, jobBody(UUID.randomUUID().toString(), "10", "1"), 404));
        assertEquals("BAD_REQUEST", code("GET", "/jobs?limit=101", null, 400));
        assertEquals("BAD_REQUEST", code("GET", "/jobs?limit=1.5", null, 400));
        assertEquals("JOB_NOT_FOUND", code("GET", "/jobs/" + UUID.randomUUID(), null, 404));
        assertEquals("BAD_REQUEST", code("GET", "/jobs/invalid", null, 400));
        var job = json(send("POST", path, jobBody(node, "10", "3")), 201);
        String session = register(node);
        var a = json(send("POST", "/workers/" + node + "/claim", session(session)), 200);
        String assignment = a.get("assignmentId").asString();
        String target = "/assignments/" + assignment + "/result";
        assertEquals(
                "WORKER_BUSY",
                code(
                        "POST",
                        "/workers/" + node + "/heartbeat",
                        heartbeat(session, "IDLE", null),
                        409));
        json(
                send(
                        "POST",
                        "/workers/" + node + "/heartbeat",
                        heartbeat(session, "BUSY", assignment)),
                200);
        for (String sum :
                java.util.List.of("0", "7.999", "16.001", "1e999", "\"12\"", "NaN", "null"))
            assertEquals(
                    "BAD_REQUEST",
                    code("PUT", target, result(node, session, 12).replace("12.0", sum), 400));
        assertEquals(
                "BAD_REQUEST",
                code(
                        "PUT",
                        target,
                        result(node, session, 12).replace("\"elapsedMs\":5", "\"elapsedMs\":1.5"),
                        400));
        assertEquals(
                "BAD_REQUEST",
                code(
                        "PUT",
                        target,
                        result(node, session, 12)
                                .replace("\"sum\":12.0", "\"sum\":12.0,\"startInclusive\":0"),
                        400));
        String other = node(), otherSession = register(other);
        assertEquals(
                "ASSIGNMENT_MISMATCH", code("PUT", target, result(other, otherSession, 12), 409));
        assertEquals(
                "ASSIGNMENT_NOT_FOUND",
                code(
                        "PUT",
                        "/assignments/" + UUID.randomUUID() + "/result",
                        result(node, session, 12),
                        404));
        clock.at = clock.at.plusSeconds(21);
        assertEquals("SESSION_EXPIRED", code("PUT", target, result(node, session, 12), 409));
        json(send("PUT", "/workers/" + node, registration(UUID.randomUUID().toString())), 200);
        assertEquals(
                0,
                json(send("GET", "/jobs/" + job.get("jobId").asString(), null), 200)
                        .get("completedParts")
                        .asInt());
    }

    @Test
    void serializesCompetingClaimsAndResultsAndHonorsMaxWorkers() throws Exception {
        String node = node(), other = node(), s = register(node), t = register(other);
        String body =
                jobBody(node, "1001", "2")
                        .replace("[\"" + node + "\"]", "[\"" + node + "\",\"" + other + "\"]");
        var job = json(send("POST", "/jobs", body), 201);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            var calls = new java.util.ArrayList<java.util.concurrent.Callable<JsonNode>>();
            for (int i = 0; i < 12; i++)
                calls.add(() -> json(send("POST", "/workers/" + node + "/claim", session(s)), 200));
            var futures = pool.invokeAll(calls);
            var a = futures.getFirst().get();
            for (var f : futures) assertEquals(a, f.get());
            assertEquals(
                    204, send("POST", "/workers/" + other + "/claim", session(t)).statusCode());
            String target = "/assignments/" + a.get("assignmentId").asString() + "/result";
            double sum =
                    ru.lansolver.numerics.PiIntegral.compute(
                                    new ru.lansolver.numerics.PiIntegral.Range(1001, 0, 0, 501))
                            .sum();
            calls.clear();
            for (int i = 0; i < 12; i++)
                calls.add(() -> json(send("PUT", target, result(node, s, sum)), 200));
            futures = pool.invokeAll(calls);
            var receipt = futures.getFirst().get();
            for (var f : futures) assertEquals(receipt, f.get());
            assertEquals(
                    1,
                    json(send("GET", "/jobs/" + job.get("jobId").asString(), null), 200)
                            .get("completedParts")
                            .asInt());
            var next = json(send("POST", "/workers/" + other + "/claim", session(t)), 200);
            assertEquals(1, next.get("partIndex").asInt());
            double remaining =
                    ru.lansolver.numerics.PiIntegral.compute(
                                    new ru.lansolver.numerics.PiIntegral.Range(1001, 1, 501, 1001))
                            .sum();
            json(
                    send(
                            "PUT",
                            "/assignments/" + next.get("assignmentId").asString() + "/result",
                            result(other, t, remaining)),
                    200);
            // Запоздавший heartbeat принятого результата не отнимает освободившийся слот.
            assertEquals(
                    "IDLE",
                    json(
                                    send(
                                            "POST",
                                            "/workers/" + node + "/heartbeat",
                                            heartbeat(s, "BUSY", a.get("assignmentId").asString())),
                                    200)
                            .get("state")
                            .asString());
        }
        String n1 = node(), n2 = node(), s1 = register(n1), s2 = register(n2);
        String single =
                jobBody(n1, "10", "1")
                        .replace("\"maxWorkers\":1", "\"maxWorkers\":2")
                        .replace("[\"" + n1 + "\"]", "[\"" + n1 + "\",\"" + n2 + "\"]");
        var one = json(send("POST", "/jobs", single), 201);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            var f1 =
                    pool.submit(
                            () -> {
                                barrier.await();
                                return send("POST", "/workers/" + n1 + "/claim", session(s1));
                            });
            var f2 =
                    pool.submit(
                            () -> {
                                barrier.await();
                                return send("POST", "/workers/" + n2 + "/claim", session(s2));
                            });
            var statuses =
                    java.util.List.of(f1.get().statusCode(), f2.get().statusCode()).stream()
                            .sorted()
                            .toList();
            assertEquals(java.util.List.of(200, 204), statuses);
        }
        var saved = json(send("GET", "/jobs/" + one.get("jobId").asString(), null), 200);
        assertEquals(1, saved.get("subtasks").size());
        assertFalse(saved.get("subtasks").get(0).get("assignment").isNull());
    }

    @Test
    void computationFailureIsTerminalAndAbortedSlotNeedsIdleAcknowledgement() throws Exception {
        String n1 = node(), n2 = node(), s1 = register(n1), s2 = register(n2);
        String body =
                jobBody(n1, "10", "3")
                        .replace("\"maxWorkers\":1", "\"maxWorkers\":2")
                        .replace("[\"" + n1 + "\"]", "[\"" + n1 + "\",\"" + n2 + "\"]");
        var job = json(send("POST", "/jobs", body), 201);
        var a = json(send("POST", "/workers/" + n1 + "/claim", session(s1)), 200);
        var b = json(send("POST", "/workers/" + n2 + "/claim", session(s2)), 200);
        String target = "/assignments/" + a.get("assignmentId").asString() + "/result";
        String failed =
                "{\"nodeId\":\""
                        + n1
                        + "\",\"sessionId\":\""
                        + s1
                        + "\",\"status\":\"FAILED\",\"elapsedMs\":3,\"error\":{\"code\":\"COMPUTATION_FAILED\",\"message\":\"test"
                        + " failure\"}}";
        var receipt = json(send("PUT", target, failed), 200);
        assertEquals(receipt, json(send("PUT", target, failed), 200));
        var saved = json(send("GET", "/jobs/" + job.get("jobId").asString(), null), 200);
        assertEquals("FAILED", saved.get("status").asString());
        assertTrue(saved.get("result").isNull());
        assertEquals("COMPUTATION_FAILED", saved.get("error").get("code").asString());
        assertEquals("ABORTED", saved.get("subtasks").get(1).get("status").asString());
        assertEquals("ABORTED", saved.get("subtasks").get(2).get("status").asString());
        assertEquals(
                "ASSIGNMENT_INACTIVE",
                code(
                        "PUT",
                        "/assignments/" + b.get("assignmentId").asString() + "/result",
                        result(n2, s2, 9),
                        409));
        assertEquals(
                "ASSIGNMENT_ABORTED",
                json(
                                send(
                                        "POST",
                                        "/workers/" + n2 + "/heartbeat",
                                        heartbeat(s2, "BUSY", b.get("assignmentId").asString())),
                                200)
                        .get("reason")
                        .asString());
        assertEquals(
                "ASSIGNMENT_INACTIVE", code("POST", "/workers/" + n2 + "/claim", session(s2), 409));
        json(send("POST", "/workers/" + n2 + "/heartbeat", heartbeat(s2, "IDLE", null)), 200);
        assertEquals(204, send("POST", "/workers/" + n2 + "/claim", session(s2)).statusCode());
    }

    @Test
    void acceptsLargeDoubleSumWithoutIntegerTruncation() throws Exception {
        String node = node(), s = register(node);
        var job = json(send("POST", "/jobs", jobBody(node, "1000000000", "1")), 201);
        var a = json(send("POST", "/workers/" + node + "/claim", session(s)), 200);
        // Допустимое число для проверки транспорта; это не подтверждение расчёта Nmax worker.
        json(
                send(
                        "PUT",
                        "/assignments/" + a.get("assignmentId").asString() + "/result",
                        result(node, s, 3141592653.589793)),
                200);
        assertEquals(
                3.141592653589793,
                json(send("GET", "/jobs/" + job.get("jobId").asString(), null), 200)
                        .get("result")
                        .asDouble(),
                1e-15);
    }

    private void metrics(String node, Long available) throws Exception {
        var body =
                (tools.jackson.databind.node.ObjectNode)
                        JSON.readTree(
                                Files.readString(
                                        Path.of("../docs/examples/measurement-linux.json")));
        body.put("measurementId", UUID.randomUUID().toString());
        var ram = (tools.jackson.databind.node.ObjectNode) body.get("memory");
        if (available == null) ram.putNull("availableBytes");
        else ram.put("availableBytes", available);
        ram.putNull("freeBytes");
        json(send("POST", "/nodes/" + node + "/measurements", body.toString()), 201);
    }

    @Test
    void admissionExplainsMissingStaleAndInsufficientResourcesAndKeepsGlobalFifo()
            throws Exception {
        String n = rawNode(), s = register(n);
        var first = json(send("POST", "/jobs", jobBody(n, "10", "1")), 201);
        assertEquals("METRICS_MISSING", first.get("eligibility").get(0).get("reason").asString());
        assertEquals(204, send("POST", "/workers/" + n + "/claim", session(s)).statusCode());
        metrics(n, null);
        assertEquals(
                "RAM_UNKNOWN",
                json(send("POST", "/workers/" + n + "/heartbeat", heartbeat(s, "IDLE", null)), 200)
                        .get("reason")
                        .asString());
        clock.at = clock.at.plusMillis(1);
        metrics(n, 134217727L);
        assertEquals(204, send("POST", "/workers/" + n + "/claim", session(s)).statusCode());
        assertEquals(
                "RAM_INSUFFICIENT",
                json(send("GET", "/jobs/" + first.get("jobId").asString(), null), 200)
                        .get("eligibility")
                        .get(0)
                        .get("reason")
                        .asString());
        clock.at = clock.at.plusMillis(1);
        metrics(n, 134217728L);
        String n2 = node(), s2 = register(n2);
        metrics(n2, 134217728L);
        var second = json(send("POST", "/jobs", jobBody(n2, "10", "1")), 201);
        assertEquals("OTHER_JOB_ACTIVE", second.get("waitingReason").asString());
        assertEquals(204, send("POST", "/workers/" + n2 + "/claim", session(s2)).statusCode());
        var a = json(send("POST", "/workers/" + n + "/claim", session(s)), 200);
        assertEquals(first.get("jobId"), a.get("jobId"));
        json(
                send(
                        "PUT",
                        "/assignments/" + a.get("assignmentId").asString() + "/result",
                        result(n, s, 30)),
                200);
        assertEquals(
                second.get("jobId"),
                json(send("POST", "/workers/" + n2 + "/claim", session(s2)), 200).get("jobId"));
    }

    private JsonNode getJob(JsonNode job) throws Exception {
        return json(send("GET", "/jobs/" + job.get("jobId").asString(), null), 200);
    }

    @Test
    void queuedDeadlineIsTerminalWithoutEligibleWorker() throws Exception {
        String node = rawNode();
        var job = json(send("POST", "/jobs", jobBody(node, "10", "2")), 201);
        assertEquals(
                "WORKER_NOT_REGISTERED", job.get("eligibility").get(0).get("reason").asString());
        assertEquals(
                clock.at.plusSeconds(600),
                java.time.Instant.parse(job.get("deadlineAt").asString()));
        clock.at = clock.at.plusSeconds(600);
        var failed = getJob(job);
        assertEquals("FAILED", failed.get("status").asString());
        assertEquals("JOB_TIMEOUT", failed.get("error").get("code").asString());
        assertTrue(failed.get("startedAt").isNull());
        assertEquals("ABORTED", failed.get("subtasks").get(0).get("status").asString());
    }

    @Test
    void lostHeartbeatFailsJobEvenWhenResultRequestIsRejectedAndReleasesStaleSlot()
            throws Exception {
        String node = node(), s = register(node);
        var job = json(send("POST", "/jobs", jobBody(node, "10", "1")), 201);
        var a = json(send("POST", "/workers/" + node + "/claim", session(s)), 200);
        clock.at = clock.at.plusSeconds(21);
        assertEquals(
                "SESSION_EXPIRED",
                code(
                        "PUT",
                        "/assignments/" + a.get("assignmentId").asString() + "/result",
                        result(node, s, 30),
                        409));
        var failed = getJob(job);
        assertEquals("FAILED", failed.get("status").asString());
        assertEquals("WORKER_LOST", failed.get("error").get("code").asString());
        assertEquals(0, failed.get("completedParts").asInt());
        String replacement = register(node);
        assertNotEquals(s, replacement);
        assertEquals(
                "SESSION_STALE",
                code(
                        "PUT",
                        "/assignments/" + a.get("assignmentId").asString() + "/result",
                        result(node, s, 30),
                        409));
        assertEquals(
                204,
                send("POST", "/workers/" + node + "/claim", session(replacement)).statusCode());
    }

    @Test
    void assignmentDeadlineRejectsLateResultAndRetainsLiveSlotUntilIdle() throws Exception {
        String node = node(), s = register(node);
        var job = json(send("POST", "/jobs", jobBody(node, "10", "2")), 201);
        var a = json(send("POST", "/workers/" + node + "/claim", session(s)), 200);
        String assignment = a.get("assignmentId").asString();
        assertEquals(
                clock.at.plusSeconds(120), java.time.Instant.parse(a.get("deadlineAt").asString()));
        for (int i = 0; i < 6; i++) {
            clock.at = clock.at.plusSeconds(19);
            json(
                    send(
                            "POST",
                            "/workers/" + node + "/heartbeat",
                            heartbeat(s, "BUSY", assignment)),
                    200);
        }
        clock.at = clock.at.plusSeconds(6);
        assertEquals(
                "ASSIGNMENT_INACTIVE",
                code("PUT", "/assignments/" + assignment + "/result", result(node, s, 15), 409));
        assertEquals("SUBTASK_TIMEOUT", getJob(job).get("error").get("code").asString());
        assertEquals(
                "ASSIGNMENT_ABORTED",
                json(
                                send(
                                        "POST",
                                        "/workers/" + node + "/heartbeat",
                                        heartbeat(s, "BUSY", assignment)),
                                200)
                        .get("reason")
                        .asString());
        assertEquals(
                "ASSIGNMENT_INACTIVE",
                code("POST", "/workers/" + node + "/claim", session(s), 409));
        json(send("POST", "/workers/" + node + "/heartbeat", heartbeat(s, "IDLE", null)), 200);
        metrics(node, 134217728L);
        var next = json(send("POST", "/jobs", jobBody(node, "10", "1")), 201);
        assertEquals(
                next.get("jobId"),
                json(send("POST", "/workers/" + node + "/claim", session(s)), 200).get("jobId"));
        assertEquals("SUBTASK_TIMEOUT", getJob(job).get("error").get("code").asString());
    }

    @Test
    void staleTelemetryCannotBeReplacedByFreshHeartbeat() throws Exception {
        String node = node(), s = register(node);
        var job = json(send("POST", "/jobs", jobBody(node, "10", "1")), 201);
        clock.at = clock.at.plusSeconds(19);
        json(send("POST", "/workers/" + node + "/heartbeat", heartbeat(s, "IDLE", null)), 200);
        clock.at = clock.at.plusSeconds(12);
        var worker =
                json(
                        send("POST", "/workers/" + node + "/heartbeat", heartbeat(s, "IDLE", null)),
                        200);
        assertEquals("IDLE", worker.get("state").asString());
        assertEquals("METRICS_STALE", worker.get("reason").asString());
        assertEquals(204, send("POST", "/workers/" + node + "/claim", session(s)).statusCode());
        metrics(node, 134217728L);
        assertEquals(
                job.get("jobId"),
                json(send("POST", "/workers/" + node + "/claim", session(s)), 200).get("jobId"));
    }

    @Test
    void maintenanceFailsLostWorkerWithoutAnyClientPolling() throws Exception {
        String node = node(), s = register(node);
        var job = json(send("POST", "/jobs", jobBody(node, "10", "1")), 201);
        json(send("POST", "/workers/" + node + "/claim", session(s)), 200);
        clock.at = clock.at.plusSeconds(21);
        long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
        String status;
        do {
            status =
                    jdbc.queryForObject(
                            "SELECT status FROM jobs WHERE job_id=?",
                            String.class,
                            job.get("jobId").asString());
            if (status.equals("FAILED")) break;
            Thread.sleep(25);
        } while (System.nanoTime() < until);
        assertEquals("FAILED", status);
        assertEquals("WORKER_LOST", getJob(job).get("error").get("code").asString());
    }
}

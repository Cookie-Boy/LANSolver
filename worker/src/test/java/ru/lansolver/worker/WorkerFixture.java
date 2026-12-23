package ru.lansolver.worker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Управляемые HTTP-сбои; настоящий сервер отдельно проверяется smoke_worker.py. */
final class WorkerFixture implements AutoCloseable {
    final HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    final java.util.concurrent.ExecutorService executor = Executors.newCachedThreadPool();
    final AtomicInteger registers = new AtomicInteger();
    final AtomicInteger claims = new AtomicInteger();
    final AtomicInteger busyHeartbeats = new AtomicInteger();
    final AtomicInteger badIdle = new AtomicInteger();
    final AtomicInteger results = new AtomicInteger();
    final List<String> registrations = Collections.synchronizedList(new ArrayList<>());
    final List<String> resultBodies = Collections.synchronizedList(new ArrayList<>());
    volatile String session = UUID.randomUUID().toString();
    final String assignment = UUID.randomUUID().toString();
    volatile boolean dropRegistration;
    volatile boolean dropClaim;
    volatile boolean dropResult;
    volatile boolean expire;
    volatile boolean abort;
    volatile boolean unavailableResult;
    volatile boolean rejectResult;
    volatile String resultRejectionCode = "ASSIGNMENT_INACTIVE";
    volatile boolean offer = true;
    volatile boolean issued;
    volatile boolean accepted;
    volatile boolean computeFinished;
    volatile Consumer<ObjectNode> mutateAssignment = n -> {};

    WorkerFixture() throws IOException {
        server.setExecutor(executor);
        server.createContext("/api/v1/", this::handle);
        server.start();
    }

    WorkerApi api() {
        return new WorkerApi(
                new WorkerConfig(
                        URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
                        WorkerConfigTest.NODE));
    }

    private synchronized void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String body =
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonNode n = WorkerApi.JSON.readTree(body);
            String path = exchange.getRequestURI().getPath();
            if (path.endsWith("/result")) {
                results.incrementAndGet();
                resultBodies.add(body);
                if (unavailableResult) {
                    error(exchange, 503, "UNAVAILABLE");
                } else if (rejectResult) {
                    offer = false;
                    abort = true;
                    error(
                            exchange,
                            resultRejectionCode.equals("ASSIGNMENT_NOT_FOUND") ? 404 : 409,
                            resultRejectionCode);
                } else {
                    accepted = true;
                    if (dropResult) {
                        dropResult = false;
                        return;
                    }
                    reply(
                            exchange,
                            WorkerApi.JSON
                                    .createObjectNode()
                                    .put("assignmentId", assignment)
                                    .put("status", n.path("status").asString())
                                    .put("receivedAt", "2026-12-23T00:00:00Z"));
                }
            } else if (path.endsWith("/claim")) {
                claims.incrementAndGet();
                if (!offer || accepted) {
                    exchange.sendResponseHeaders(204, -1);
                    return;
                }
                issued = true;
                if (dropClaim) {
                    dropClaim = false;
                    return;
                }
                var response =
                        WorkerApi.JSON
                                .createObjectNode()
                                .put("assignmentId", assignment)
                                .put("jobId", UUID.randomUUID().toString())
                                .put("subtaskId", UUID.randomUUID().toString())
                                .put("nodeId", WorkerConfigTest.NODE)
                                .put("sessionId", session)
                                .put("moduleId", "pi-midpoint")
                                .put("moduleVersion", "1")
                                .put("steps", 1001)
                                .put("parts", 1)
                                .put("partIndex", 0)
                                .put("startInclusive", 0)
                                .put("endExclusive", 1001)
                                .put("status", "ACTIVE");
                mutateAssignment.accept(response);
                reply(exchange, response);
            } else if (path.endsWith("/heartbeat")) {
                boolean busy = n.path("state").asString().equals("BUSY");
                if (busy) busyHeartbeats.incrementAndGet();
                if (!busy && issued && !accepted && (!abort || !computeFinished))
                    badIdle.incrementAndGet();
                if (expire) {
                    expire = false;
                    offer = false;
                    session = UUID.randomUUID().toString();
                    error(exchange, 409, "SESSION_STALE");
                } else {
                    var response = worker("unused");
                    if (abort && busy) response.put("reason", "ASSIGNMENT_ABORTED");
                    reply(exchange, response);
                }
            } else {
                registers.incrementAndGet();
                registrations.add(body);
                if (dropRegistration) {
                    dropRegistration = false;
                    return;
                }
                reply(exchange, worker(n.path("instanceId").asString()));
            }
        }
    }

    private ObjectNode worker(String instance) {
        return WorkerApi.JSON
                .createObjectNode()
                .put("nodeId", WorkerConfigTest.NODE)
                .put("instanceId", instance)
                .put("sessionId", session)
                .put("workerVersion", "0.1.0")
                .put("moduleId", "pi-midpoint")
                .put("moduleVersion", "1")
                .put("heartbeatIntervalSeconds", 1)
                .put("sessionTimeoutSeconds", 8)
                .putNull("reason");
    }

    private static void reply(HttpExchange exchange, JsonNode n) throws IOException {
        byte[] bytes = n.toString().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void error(HttpExchange exchange, int status, String code) throws IOException {
        byte[] bytes =
                WorkerApi.JSON
                        .createObjectNode()
                        .put("code", code)
                        .put("message", "test failure")
                        .toString()
                        .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}

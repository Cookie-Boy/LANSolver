package ru.lansolver.worker;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

class WorkerApiTest {
    @Test
    void timeoutCoversStalledResponseBody() throws Exception {
        var release = new CountDownLatch(1);
        withServer(
                (exchange) -> {
                    try (exchange) {
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        exchange.sendResponseHeaders(200, 100);
                        exchange.getResponseBody().write('{');
                        exchange.getResponseBody().flush();
                        try {
                            release.await(3, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                },
                api -> {
                    long start = System.nanoTime();
                    try {
                        assertThrows(
                                IOException.class,
                                () -> api.register(java.util.UUID.randomUUID().toString()));
                        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2));
                    } finally {
                        release.countDown();
                    }
                });
    }

    @Test
    void rejectsOversizedResponseBeforeReadingWholeBody() throws Exception {
        withServer(
                exchange -> {
                    try (exchange) {
                        exchange.getResponseHeaders().set("Content-Type", "application/json");
                        byte[] bytes = new byte[300 * 1024];
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    }
                },
                api ->
                        assertThrows(
                                IOException.class,
                                () -> api.register(java.util.UUID.randomUUID().toString())));
    }

    @Test
    void distinguishesSessionErrorsFromRetryableServerErrors() {
        assertTrue(new WorkerApi.ApiFailure(503, "UNAVAILABLE", "x").retryable());
        assertFalse(new WorkerApi.ApiFailure(409, "RESULT_CONFLICT", "x").retryable());
        assertFalse(new WorkerApi.ApiFailure(409, "RESULT_CONFLICT", "x").sessionLost());
        for (String code : new String[] {"SESSION_STALE", "SESSION_EXPIRED", "WORKER_NOT_FOUND"}) {
            assertTrue(new WorkerApi.ApiFailure(409, code, "x").sessionLost());
        }
    }

    @Test
    void rejectsDuplicateJsonKeysAndTrailingValues() throws Exception {
        for (String body : new String[] {"{\"a\":1,\"a\":2}", "{} {}"}) {
            withServer(
                    exchange -> {
                        try (exchange) {
                            byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                            exchange.getResponseHeaders().set("Content-Type", "application/json");
                            exchange.sendResponseHeaders(200, bytes.length);
                            exchange.getResponseBody().write(bytes);
                        }
                    },
                    api ->
                            assertThrows(
                                    IllegalArgumentException.class,
                                    () -> api.register(java.util.UUID.randomUUID().toString())));
        }
    }

    private interface ApiAction {
        void run(WorkerApi api) throws Exception;
    }

    private static void withServer(com.sun.net.httpserver.HttpHandler handler, ApiAction action)
            throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        server.createContext("/", handler);
        server.start();
        try (var api =
                new WorkerApi(
                        new WorkerConfig(
                                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                                WorkerConfigTest.NODE),
                        Duration.ofMillis(500))) {
            action.run(api);
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}

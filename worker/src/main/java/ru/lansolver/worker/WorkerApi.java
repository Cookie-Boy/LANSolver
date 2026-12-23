package ru.lansolver.worker;

import ru.lansolver.numerics.PiIntegral;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

final class WorkerApi implements AutoCloseable {
    static final String VERSION = "0.1.0";
    static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                    .build();
    private final WorkerConfig config;
    private final Duration timeout;
    private final HttpClient client;

    record Session(String id, long intervalMillis, long timeoutMillis) {}

    record Assignment(String id, PiIntegral.Range range) {}

    static final class ApiFailure extends RuntimeException {
        final int status;
        final String code;

        ApiFailure(int status, String code, String message) {
            super("HTTP " + status + " " + code + ": " + message);
            this.status = status;
            this.code = code;
        }

        boolean retryable() {
            return status >= 500 || status == 429 || status == 408;
        }

        boolean sessionLost() {
            return java.util.Set.of("SESSION_STALE", "SESSION_EXPIRED", "WORKER_NOT_FOUND")
                    .contains(code);
        }
    }

    WorkerApi(WorkerConfig config) {
        this(config, Duration.ofSeconds(3));
    }

    WorkerApi(WorkerConfig config, Duration timeout) {
        this.config = config;
        this.timeout = timeout;
        client =
                HttpClient.newBuilder()
                        .connectTimeout(timeout)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    Session register(String instanceId) throws IOException {
        ObjectNode body =
                JSON.createObjectNode()
                        .put("instanceId", instanceId)
                        .put("workerVersion", VERSION)
                        .put("moduleId", PiIntegral.MODULE_ID)
                        .put("moduleVersion", PiIntegral.MODULE_VERSION);
        JsonNode response = request("PUT", workerPath(), body.toString(), false);
        identity(response, "nodeId", config.nodeId());
        identity(response, "instanceId", instanceId);
        identity(response, "workerVersion", VERSION);
        module(response);
        String session = uuid(response, "sessionId");
        long interval = integer(response, "heartbeatIntervalSeconds", 1, 3600) * 1000;
        long expiry = integer(response, "sessionTimeoutSeconds", 2, 86400) * 1000;
        if (interval >= expiry) throw protocol("Недопустимый интервал heartbeat");
        return new Session(session, interval, expiry);
    }

    String heartbeat(Session session, String assignmentId) throws IOException {
        ObjectNode body =
                JSON.createObjectNode()
                        .put("sessionId", session.id())
                        .put("state", assignmentId == null ? "IDLE" : "BUSY");
        if (assignmentId == null) body.putNull("assignmentId");
        else body.put("assignmentId", assignmentId);
        JsonNode response = request("POST", workerPath() + "/heartbeat", body.toString(), false);
        identity(response, "nodeId", config.nodeId());
        identity(response, "sessionId", session.id());
        JsonNode reason = response.get("reason");
        if (reason == null || !(reason.isNull() || reason.isString()))
            throw protocol("Неверный reason heartbeat");
        return reason.isNull() ? null : reason.asString();
    }

    Assignment claim(Session session) throws IOException {
        JsonNode response =
                request(
                        "POST",
                        workerPath() + "/claim",
                        JSON.createObjectNode().put("sessionId", session.id()).toString(),
                        true);
        if (response == null) return null;
        identity(response, "nodeId", config.nodeId());
        identity(response, "sessionId", session.id());
        identity(response, "status", "ACTIVE");
        module(response);
        uuid(response, "jobId");
        uuid(response, "subtaskId");
        String id = uuid(response, "assignmentId");
        int steps = (int) integer(response, "steps", 1, PiIntegral.MAX_STEPS);
        int parts = (int) integer(response, "parts", 1, PiIntegral.MAX_PARTS);
        int index = (int) integer(response, "partIndex", 0, parts - 1);
        var range =
                new PiIntegral.Range(
                        steps,
                        index,
                        (int) integer(response, "startInclusive", 0, steps - 1),
                        (int) integer(response, "endExclusive", 1, steps));
        if (!PiIntegral.partition(steps, parts).get(index).equals(range))
            throw protocol("Диапазон не совпадает с N/K");
        return new Assignment(id, range);
    }

    String resultBody(Session session, Double sum, long elapsedMillis, String error) {
        var body =
                JSON.createObjectNode()
                        .put("nodeId", config.nodeId())
                        .put("sessionId", session.id())
                        .put("status", error == null ? "SUCCEEDED" : "FAILED")
                        .put("elapsedMs", elapsedMillis);
        if (error == null) body.put("sum", sum);
        else body.putObject("error").put("code", "COMPUTATION_FAILED").put("message", error);
        return body.toString();
    }

    void result(Assignment assignment, String body) throws IOException {
        JsonNode response =
                request("PUT", "/api/v1/assignments/" + assignment.id() + "/result", body, false);
        identity(response, "assignmentId", assignment.id());
        identity(response, "status", text(JSON.readTree(body), "status"));
        try {
            Instant.parse(text(response, "receivedAt"));
        } catch (RuntimeException e) {
            throw protocol("Неверный receivedAt в подтверждении");
        }
    }

    private String workerPath() {
        return "/api/v1/workers/" + config.nodeId();
    }

    private JsonNode request(String method, String path, String body, boolean allowEmpty)
            throws IOException {
        var request =
                HttpRequest.newBuilder(config.server().resolve(path))
                        .timeout(timeout)
                        .header("Content-Type", "application/json; charset=utf-8")
                        .header("Accept", "application/json")
                        .method(
                                method,
                                HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
        var future = client.sendAsync(request, info -> limitedBody());
        HttpResponse<byte[]> response;
        try {
            response = future.copy().orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).join();
        } catch (CompletionException e) {
            future.cancel(true);
            throw new IOException("Сетевая ошибка/timeout " + method + " " + path, e.getCause());
        }
        if (response.statusCode() == 204 && allowEmpty && response.body().length == 0) return null;
        if (response.body().length > 256 * 1024) throw protocol("Ответ больше 256 KiB");
        JsonNode parsed;
        try {
            parsed = JSON.readTree(response.body());
        } catch (RuntimeException e) {
            if (response.statusCode() != 200)
                throw new ApiFailure(response.statusCode(), "INVALID_ERROR_BODY", "Ответ не JSON");
            throw protocol("Ответ не является корректным JSON");
        }
        if (response.statusCode() != 200) {
            throw new ApiFailure(
                    response.statusCode(),
                    parsed == null
                            ? "INVALID_ERROR_BODY"
                            : parsed.path("code").asString("INVALID_ERROR_BODY"),
                    parsed == null
                            ? "Пустой ответ"
                            : parsed.path("message").asString("Ошибка сервера"));
        }
        if (parsed == null
                || !parsed.isObject()
                || !response.headers()
                        .firstValue("Content-Type")
                        .orElse("")
                        .toLowerCase(java.util.Locale.ROOT)
                        .startsWith("application/json")) {
            throw protocol("Ожидается JSON object с Content-Type application/json");
        }
        return parsed;
    }

    private static HttpResponse.BodySubscriber<byte[]> limitedBody() {
        var downstream = HttpResponse.BodySubscribers.ofByteArray();
        return new HttpResponse.BodySubscriber<>() {
            private Flow.Subscription subscription;
            private int remaining = 256 * 1024;

            @Override
            public CompletionStage<byte[]> getBody() {
                return downstream.getBody();
            }

            @Override
            public void onSubscribe(Flow.Subscription value) {
                subscription = value;
                downstream.onSubscribe(value);
            }

            @Override
            public void onNext(List<ByteBuffer> buffers) {
                long size = buffers.stream().mapToLong(ByteBuffer::remaining).sum();
                if (size > remaining) {
                    subscription.cancel();
                    downstream.onError(new IOException("Ответ больше 256 KiB"));
                } else {
                    remaining -= (int) size;
                    downstream.onNext(buffers);
                }
            }

            @Override
            public void onError(Throwable error) {
                downstream.onError(error);
            }

            @Override
            public void onComplete() {
                downstream.onComplete();
            }
        };
    }

    private static void module(JsonNode n) {
        identity(n, "moduleId", PiIntegral.MODULE_ID);
        identity(n, "moduleVersion", PiIntegral.MODULE_VERSION);
    }

    private static String uuid(JsonNode n, String field) {
        return WorkerConfig.uuid(text(n, field));
    }

    private static String text(JsonNode n, String field) {
        JsonNode value = n.get(field);
        if (value == null || !value.isString()) throw protocol("Ожидается строка " + field);
        return value.asString();
    }

    private static void identity(JsonNode n, String field, String expected) {
        if (!expected.equals(text(n, field))) throw protocol("Не совпадает " + field);
    }

    private static long integer(JsonNode n, String field, long min, long max) {
        JsonNode value = n.get(field);
        if (value == null || !value.isNumber()) throw protocol("Ожидается целое " + field);
        try {
            long result = value.decimalValue().longValueExact();
            if (result < min || result > max) throw protocol("Вне пределов " + field);
            return result;
        } catch (ArithmeticException e) {
            throw protocol("Ожидается целое " + field);
        }
    }

    private static IllegalArgumentException protocol(String message) {
        return new IllegalArgumentException("Ошибка протокола: " + message);
    }

    @Override
    public void close() {
        client.shutdownNow();
    }
}

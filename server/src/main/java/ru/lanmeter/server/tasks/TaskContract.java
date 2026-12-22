package ru.lanmeter.server.tasks;

import static ru.lanmeter.server.tasks.TaskModel.*;

import ru.lanmeter.server.telemetry.ApiException;
import ru.lanmeter.server.telemetry.Contract;
import ru.lansolver.numerics.PiIntegral;

import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

final class TaskContract {
    private TaskContract() {}

    static ApiException bad(String message) {
        return new ApiException(400, "BAD_REQUEST", message);
    }

    static void object(JsonNode n, String... fields) {
        if (n == null || !n.isObject() || !new HashSet<>(n.propertyNames()).equals(Set.of(fields)))
            throw bad("Отсутствующее или неизвестное поле JSON");
    }

    static String text(JsonNode n, int max) {
        if (n == null || !n.isString()) throw bad("Ожидается строка");
        String s = n.asString();
        if (s.isBlank() || s.codePointCount(0, s.length()) > max)
            throw bad("Недопустимая длина строки");
        return s;
    }

    static String uuid(JsonNode n) {
        return Contract.uuid(text(n, 36));
    }

    static long integer(JsonNode n, long min, long max) {
        if (n == null || !n.isNumber()) throw bad("Ожидается целое число");
        try {
            long value = n.decimalValue().longValueExact();
            if (value < min || value > max) throw bad("Число вне допустимых пределов");
            return value;
        } catch (ArithmeticException e) {
            throw bad("Ожидается целое число в допустимых пределах");
        }
    }

    static void module(String id, String version) {
        if (!PiIntegral.MODULE_ID.equals(id) || !PiIntegral.MODULE_VERSION.equals(version))
            throw new ApiException(
                    400, "UNSUPPORTED_MODULE", "Поддерживается pi-midpoint версии 1");
    }

    static CreateJob job(JsonNode n) {
        object(n, "moduleId", "moduleVersion", "steps", "parts", "maxWorkers", "nodeIds");
        String id = text(n.get("moduleId"), 64), version = text(n.get("moduleVersion"), 64);
        module(id, version);
        int steps = (int) integer(n.get("steps"), 1, PiIntegral.MAX_STEPS);
        int parts = (int) integer(n.get("parts"), 1, PiIntegral.MAX_PARTS);
        try {
            PiIntegral.validateParameters(steps, parts);
        } catch (IllegalArgumentException e) {
            throw bad(e.getMessage());
        }
        var ids = n.get("nodeIds");
        if (ids == null || !ids.isArray() || ids.isEmpty() || ids.size() > 128)
            throw bad("Требуется 1–128 nodeIds");
        var nodes = new ArrayList<String>();
        for (var item : ids) nodes.add(uuid(item));
        if (new HashSet<>(nodes).size() != nodes.size()) throw bad("Повтор nodeId");
        int max = (int) integer(n.get("maxWorkers"), 1, Math.min(2, nodes.size()));
        return new CreateJob(id, version, steps, parts, max, nodes.stream().sorted().toList());
    }

    static Registration registration(JsonNode n) {
        object(n, "instanceId", "workerVersion", "moduleId", "moduleVersion");
        String id = text(n.get("moduleId"), 64), version = text(n.get("moduleVersion"), 64);
        module(id, version);
        return new Registration(
                uuid(n.get("instanceId")), text(n.get("workerVersion"), 64), id, version);
    }

    static String session(JsonNode n) {
        object(n, "sessionId");
        return uuid(n.get("sessionId"));
    }

    static Heartbeat heartbeat(JsonNode n) {
        object(n, "sessionId", "state", "assignmentId");
        String state = text(n.get("state"), 16);
        if (!Set.of("IDLE", "BUSY").contains(state)) throw bad("state должен быть IDLE или BUSY");
        String assignment = n.get("assignmentId").isNull() ? null : uuid(n.get("assignmentId"));
        if (state.equals("IDLE") != (assignment == null))
            throw bad("IDLE требует null, BUSY требует assignmentId");
        return new Heartbeat(uuid(n.get("sessionId")), state, assignment);
    }

    static Result result(JsonNode n) {
        if (n == null || !n.isObject()) throw bad("Ожидается объект JSON");
        String status = text(n.get("status"), 16);
        Double sum = null;
        Failure error = null;
        if (status.equals("SUCCEEDED")) {
            object(n, "nodeId", "sessionId", "status", "sum", "elapsedMs");
            var value = n.get("sum");
            if (!value.isNumber()) throw bad("sum должна быть числом");
            sum = value.decimalValue().doubleValue();
            if (!Double.isFinite(sum)) throw bad("sum должна быть конечной");
        } else if (status.equals("FAILED")) {
            object(n, "nodeId", "sessionId", "status", "error", "elapsedMs");
            var value = n.get("error");
            object(value, "code", "message");
            if (!text(value.get("code"), 64).equals("COMPUTATION_FAILED"))
                throw bad("Допустима только ошибка COMPUTATION_FAILED");
            error = new Failure("COMPUTATION_FAILED", text(value.get("message"), 1024));
        } else throw bad("status должен быть SUCCEEDED или FAILED");
        return new Result(
                uuid(n.get("nodeId")),
                uuid(n.get("sessionId")),
                status,
                sum,
                integer(n.get("elapsedMs"), 0, 604800000),
                error);
    }
}

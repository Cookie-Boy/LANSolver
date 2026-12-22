package ru.lanmeter.server.telemetry;

public final class ApiException extends RuntimeException {
    final int status;
    final String code;

    public ApiException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    static ApiException bad(String message) {
        return new ApiException(400, "BAD_REQUEST", message);
    }

    static ApiException missing() {
        return new ApiException(404, "NODE_NOT_FOUND", "Узел не зарегистрирован");
    }
}

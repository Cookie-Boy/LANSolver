package ru.lanmeter.server.telemetry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;

@RestControllerAdvice(
        assignableTypes = {
            TelemetryController.class,
            AnalysisController.class,
            ru.lanmeter.server.tasks.TaskController.class
        })
public class ApiErrors {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

    public record Error(String code, String message) {}

    @ExceptionHandler(ApiException.class)
    ResponseEntity<Error> contract(ApiException e) {
        return ResponseEntity.status(e.status).body(new Error(e.code, e.getMessage()));
    }

    @ExceptionHandler({
        MissingServletRequestParameterException.class,
        MethodArgumentTypeMismatchException.class,
        IOException.class
    })
    ResponseEntity<Error> bad(Exception e) {
        return ResponseEntity.badRequest()
                .body(new Error("BAD_REQUEST", "Некорректный запрос или параметры"));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Error> internal(Exception e) {
        LOG.error("API operation failed", e);
        return ResponseEntity.internalServerError()
                .body(new Error("INTERNAL_ERROR", "Внутренняя ошибка сервера"));
    }
}

package ru.lanmeter.server.diagnostics;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DiagnosticController {
    @GetMapping("/api/health")
    public Diagnostic health() {
        return new Diagnostic("LANSolver", "UP", "foundation");
    }

    public record Diagnostic(String application, String status, String stage) {}
}

package ru.lanmeter.server.telemetry;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.time.Instant;

@RestController
@RequestMapping("/api/v1/nodes/{nodeId}")
public final class AnalysisController {
    private final AnalysisStore store;

    public AnalysisController(AnalysisStore store) {
        this.store = store;
    }

    @GetMapping("/analysis")
    public AnalysisSummary.Result analysis(
            @PathVariable String nodeId, @RequestParam String from, @RequestParam String to) {
        return store.analyze(Contract.uuid(nodeId), Contract.time(from), Contract.time(to));
    }

    @GetMapping("/history.csv")
    public void csv(
            @PathVariable String nodeId,
            @RequestParam String from,
            @RequestParam String to,
            HttpServletResponse response) {
        String id = Contract.uuid(nodeId);
        Instant start = Contract.time(from);
        Instant end = Contract.time(to);
        // Готовим файл до отправки заголовков, чтобы ошибка БД осталась JSON-ошибкой.
        try (var file = store.export(id, start, end)) {
            response.setContentType("text/csv;charset=UTF-8");
            response.setHeader("Cache-Control", "no-store");
            response.setHeader(
                    "Content-Disposition",
                    "attachment; filename=\"lansolver-"
                            + id
                            + "-"
                            + filename(start)
                            + "-"
                            + filename(end)
                            + ".csv\"");
            response.setHeader("X-LANmeter-Measurement-Count", Long.toString(file.measurements()));
            response.setHeader("X-LANmeter-Filesystem-Count", Long.toString(file.filesystems()));
            response.setContentLengthLong(Files.size(file.path()));
            Files.copy(file.path(), response.getOutputStream());
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static String filename(Instant at) {
        return Contract.format(at).replace("-", "").replace(":", "");
    }
}

package ru.lanmeter.server.telemetry;

import static ru.lanmeter.server.telemetry.Model.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

@RestController
@RequestMapping("/api/v1/nodes")
public class TelemetryController {
    private final TelemetryStore store;

    public TelemetryController(TelemetryStore store) {
        this.store = store;
    }

    @PutMapping("/{nodeId}")
    public NodeDetail put(@PathVariable String nodeId, HttpServletRequest request)
            throws IOException {
        return store.put(
                Contract.uuid(nodeId), Contract.info(Contract.body(request)), source(request));
    }

    @PostMapping("/{nodeId}/measurements")
    public ResponseEntity<Receipt> post(@PathVariable String nodeId, HttpServletRequest request)
            throws IOException {
        Accepted accepted =
                store.post(
                        Contract.uuid(nodeId),
                        Contract.measurement(Contract.body(request)),
                        source(request));
        return ResponseEntity.status(accepted.created() ? 201 : 200).body(accepted.receipt());
    }

    @GetMapping
    public NodeList list() {
        return store.list();
    }

    @GetMapping("/{nodeId}")
    public NodeDetail get(@PathVariable String nodeId) {
        return store.get(Contract.uuid(nodeId));
    }

    @GetMapping("/{nodeId}/measurements")
    public History history(
            @PathVariable String nodeId,
            @RequestParam String from,
            @RequestParam String to,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(required = false) String cursor) {
        return store.history(
                Contract.uuid(nodeId), Contract.time(from), Contract.time(to), limit, cursor);
    }

    private static String source(HttpServletRequest request) {
        String ip = request.getRemoteAddr();
        int zone = ip.indexOf('%');
        return zone < 0 ? ip : ip.substring(0, zone);
    }
}

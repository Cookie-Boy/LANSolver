package ru.lanmeter.server.tasks;

import static ru.lanmeter.server.tasks.TaskModel.*;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import ru.lanmeter.server.telemetry.Contract;
import ru.lansolver.numerics.PiIntegral;

import java.io.IOException;
import java.net.URI;
import java.util.List;

@RestController
@RequestMapping("/api/v1")
public class TaskController {
    private final TaskStore store;

    public TaskController(TaskStore store) {
        this.store = store;
    }

    @GetMapping("/modules")
    public Items<TaskModel.Module> modules() {
        return new Items<>(
                List.of(
                        new TaskModel.Module(
                                PiIntegral.MODULE_ID,
                                PiIntegral.MODULE_VERSION,
                                1,
                                PiIntegral.MAX_STEPS,
                                PiIntegral.MAX_PARTS,
                                2)));
    }

    @PostMapping("/jobs")
    public ResponseEntity<Job> create(HttpServletRequest request) throws IOException {
        Job job = store.create(TaskContract.job(Contract.body(request)));
        return ResponseEntity.created(URI.create("/api/v1/jobs/" + job.jobId())).body(job);
    }

    @GetMapping("/jobs")
    public Items<Job> jobs(@RequestParam(defaultValue = "20") int limit) {
        return store.list(limit);
    }

    @GetMapping("/jobs/{jobId}")
    public Job job(@PathVariable String jobId) {
        return store.get(Contract.uuid(jobId));
    }

    @GetMapping("/workers")
    public Items<Worker> workers(@RequestParam(defaultValue = "100") int limit) {
        return store.workers(limit);
    }

    @PutMapping("/workers/{nodeId}")
    public Worker register(@PathVariable String nodeId, HttpServletRequest request)
            throws IOException {
        return store.register(
                Contract.uuid(nodeId), TaskContract.registration(Contract.body(request)));
    }

    @PostMapping("/workers/{nodeId}/heartbeat")
    public Worker heartbeat(@PathVariable String nodeId, HttpServletRequest request)
            throws IOException {
        return store.heartbeat(
                Contract.uuid(nodeId), TaskContract.heartbeat(Contract.body(request)));
    }

    @PostMapping("/workers/{nodeId}/claim")
    public ResponseEntity<Assignment> claim(@PathVariable String nodeId, HttpServletRequest request)
            throws IOException {
        Assignment a =
                store.claim(Contract.uuid(nodeId), TaskContract.session(Contract.body(request)));
        return a == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(a);
    }

    @PutMapping("/assignments/{assignmentId}/result")
    public Receipt result(@PathVariable String assignmentId, HttpServletRequest request)
            throws IOException {
        return store.result(
                Contract.uuid(assignmentId), TaskContract.result(Contract.body(request)));
    }
}

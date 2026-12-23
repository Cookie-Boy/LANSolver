package ru.lanmeter.server.tasks;

import static ru.lanmeter.server.tasks.TaskModel.*;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import ru.lanmeter.server.telemetry.ApiException;
import ru.lanmeter.server.telemetry.Contract;
import ru.lanmeter.server.telemetry.Schema;
import ru.lansolver.numerics.PiIntegral;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Supplier;

/** Все изменения задач и слотов проходят через одну транзакционную блокировку H2. */
@Component
public final class TaskStore {
    private static final int HEARTBEAT_INTERVAL_SECONDS = 5;
    private static final int SESSION_TIMEOUT_SECONDS = 20;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate write;
    private final TransactionTemplate read;
    private final Clock clock;
    private final TaskResources resources;
    private final long jobTimeoutSeconds;
    private final long assignmentTimeoutSeconds;
    private final String epoch = UUID.randomUUID().toString();

    public TaskStore(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactions,
            Schema schema,
            Clock clock,
            TaskResources resources,
            @org.springframework.beans.factory.annotation.Value(
                            "${lansolver.tasks.job-timeout-seconds:600}")
                    long jobTimeoutSeconds,
            @org.springframework.beans.factory.annotation.Value(
                            "${lansolver.tasks.assignment-timeout-seconds:120}")
                    long assignmentTimeoutSeconds) {
        if (jobTimeoutSeconds < 1
                || jobTimeoutSeconds > 86400
                || assignmentTimeoutSeconds < 1
                || assignmentTimeoutSeconds > 86400)
            throw new IllegalArgumentException("Task timeouts must be 1–86400 seconds");
        this.jobTimeoutSeconds = jobTimeoutSeconds;
        this.assignmentTimeoutSeconds = assignmentTimeoutSeconds;
        this.jdbc = jdbc;
        this.clock = clock;
        this.resources = resources;
        write = new TransactionTemplate(transactions);
        read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        write.execute(
                tx -> {
                    lock();
                    for (String job :
                            jdbc.query(
                                    "SELECT job_id FROM jobs WHERE status IN ('QUEUED','RUNNING')",
                                    (r, n) -> r.getString(1)))
                        failJob(
                                job,
                                new Failure(
                                        "SERVER_RESTARTED",
                                        "Сервер перезапущен во время незавершённой задачи"),
                                now());
                    jdbc.update(
                            "UPDATE assignments SET slot_node_id=NULL WHERE slot_node_id IS NOT"
                                + " NULL AND node_id IN (SELECT node_id FROM workers WHERE"
                                + " server_epoch<>?)",
                            epoch);
                    return null;
                });
    }

    private void lock() {
        jdbc.queryForObject("SELECT id FROM task_lock WHERE id=1 FOR UPDATE", Integer.class);
    }

    private <T> T change(Supplier<T> operation) {
        ApiException[] rejection = new ApiException[1];
        T value =
                write.execute(
                        tx -> {
                            lock();
                            expire(now());
                            // HTTP-отказ откатывает только операцию, сохраняя уже обнаруженный
                            // timeout/FAILED.
                            Object savepoint = tx.createSavepoint();
                            try {
                                return operation.get();
                            } catch (ApiException e) {
                                tx.rollbackToSavepoint(savepoint);
                                rejection[0] = e;
                                return null;
                            } finally {
                                tx.releaseSavepoint(savepoint);
                            }
                        });
        if (rejection[0] != null) throw rejection[0];
        return value;
    }

    public void maintain() {
        write.execute(
                tx -> {
                    lock();
                    expire(now());
                    return null;
                });
    }

    private void expire(OffsetDateTime at) {
        for (String job :
                jdbc.query(
                        "SELECT job_id FROM jobs WHERE status IN ('QUEUED','RUNNING') AND"
                            + " deadline_at<=?",
                        (r, n) -> r.getString(1),
                        at))
            failJob(job, new Failure("JOB_TIMEOUT", "Истёк общий срок задачи"), at);
        for (String job :
                jdbc.query(
                        "SELECT DISTINCT job_id FROM assignments WHERE status='ACTIVE' AND"
                            + " deadline_at<=?",
                        (r, n) -> r.getString(1),
                        at))
            failJob(job, new Failure("SUBTASK_TIMEOUT", "Истёк срок назначенной части"), at);
        for (String job :
                jdbc.query(
                        "SELECT DISTINCT a.job_id FROM assignments a JOIN workers w ON"
                            + " w.node_id=a.node_id WHERE a.status='ACTIVE' AND"
                            + " (w.last_heartbeat_at<? OR w.server_epoch<>?)",
                        (r, n) -> r.getString(1),
                        at.minusSeconds(SESSION_TIMEOUT_SECONDS),
                        epoch))
            failJob(job, new Failure("WORKER_LOST", "Потерян heartbeat исполнителя"), at);
        jdbc.update(
                "UPDATE assignments SET slot_node_id=NULL WHERE status='ABORTED' AND slot_node_id"
                    + " IS NOT NULL AND node_id IN (SELECT node_id FROM workers WHERE"
                    + " last_heartbeat_at<? OR server_epoch<>?)",
                at.minusSeconds(SESSION_TIMEOUT_SECONDS),
                epoch);
    }

    private OffsetDateTime now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS).atOffset(ZoneOffset.UTC);
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static String time(ResultSet rs, String key) throws SQLException {
        var value = rs.getObject(key, OffsetDateTime.class);
        return value == null ? null : Contract.format(value.toInstant());
    }

    private static Failure failure(ResultSet rs) throws SQLException {
        String code = rs.getString("error_code");
        return code == null ? null : new Failure(code, rs.getString("error_message"));
    }

    private static ApiException missing(String kind) {
        return new ApiException(404, kind + "_NOT_FOUND", "Не найден: " + kind);
    }

    private void nodeExists(String node) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM nodes WHERE node_id=?", Integer.class, node)
                == 0) throw missing("NODE");
    }

    public Job create(CreateJob input) {
        return change(
                () -> {
                    input.nodeIds().forEach(this::nodeExists);
                    String jobId = id();
                    jdbc.update(
                            "INSERT INTO"
                                + " jobs(job_id,module_id,module_version,steps,parts,max_workers,status,created_at,deadline_at)"
                                + " VALUES(?,?,?,?,?,?,'QUEUED',?,?)",
                            jobId,
                            input.moduleId(),
                            input.moduleVersion(),
                            input.steps(),
                            input.parts(),
                            input.maxWorkers(),
                            now(),
                            now().plusSeconds(jobTimeoutSeconds));
                    for (String node : input.nodeIds())
                        jdbc.update("INSERT INTO job_nodes VALUES(?,?)", jobId, node);
                    for (var range : PiIntegral.partition(input.steps(), input.parts()))
                        jdbc.update(
                                "INSERT INTO subtasks VALUES(?,?,?,?,?,'PENDING')",
                                id(),
                                jobId,
                                range.partIndex(),
                                range.startInclusive(),
                                range.endExclusive());
                    return job(jobId);
                });
    }

    public Job get(String jobId) {
        maintain();
        return read.execute(tx -> job(jobId));
    }

    public Items<Job> list(int limit) {
        if (limit < 1 || limit > 100) throw TaskContract.bad("limit должен быть 1–100");
        maintain();
        return read.execute(
                tx ->
                        new Items<>(
                                jdbc
                                        .query(
                                                "SELECT job_id FROM jobs ORDER BY sequence_id DESC"
                                                        + " LIMIT ?",
                                                (rs, n) -> rs.getString(1),
                                                limit)
                                        .stream()
                                        .map(this::job)
                                        .toList()));
    }

    private Job job(String jobId) {
        return jdbc
                .query(
                        "SELECT * FROM jobs WHERE job_id=?",
                        (rs, n) ->
                                new Job(
                                        jobId,
                                        rs.getString("module_id"),
                                        rs.getString("module_version"),
                                        rs.getInt("steps"),
                                        rs.getInt("parts"),
                                        rs.getInt("max_workers"),
                                        jdbc.query(
                                                "SELECT node_id FROM job_nodes WHERE job_id=? ORDER"
                                                        + " BY node_id",
                                                (r, i) -> r.getString(1),
                                                jobId),
                                        rs.getString("status"),
                                        rs.getInt("completed_parts"),
                                        time(rs, "created_at"),
                                        time(rs, "started_at"),
                                        time(rs, "finished_at"),
                                        rs.getObject("result", Double.class),
                                        failure(rs),
                                        jdbc.query(
                                                "SELECT * FROM subtasks WHERE job_id=? ORDER BY"
                                                        + " part_index",
                                                (r, i) ->
                                                        new Subtask(
                                                                r.getString("subtask_id"),
                                                                r.getInt("part_index"),
                                                                r.getInt("start_inclusive"),
                                                                r.getInt("end_exclusive"),
                                                                r.getString("status"),
                                                                assignmentFor(
                                                                        r.getString("subtask_id"))),
                                                jobId),
                                        waitingReason(jobId, rs.getString("status")),
                                        eligibility(jobId, rs.getString("status")),
                                        time(rs, "deadline_at")),
                        jobId)
                .stream()
                .findFirst()
                .orElseThrow(() -> missing("JOB"));
    }

    private Assignment assignmentFor(String subtask) {
        return jdbc
                .query(ASSIGNMENT_SQL + " WHERE a.subtask_id=?", this::assignment, subtask)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private static final String ASSIGNMENT_SQL =
            "SELECT"
                + " a.*,j.module_id,j.module_version,j.steps,j.parts,s.part_index,s.start_inclusive,s.end_exclusive"
                + " FROM assignments a JOIN jobs j ON j.job_id=a.job_id JOIN subtasks s ON"
                + " s.subtask_id=a.subtask_id";

    private Assignment assignment(ResultSet r, int row) throws SQLException {
        return new Assignment(
                r.getString("assignment_id"),
                r.getString("job_id"),
                r.getString("subtask_id"),
                r.getString("node_id"),
                r.getString("session_id"),
                r.getString("module_id"),
                r.getString("module_version"),
                r.getInt("steps"),
                r.getInt("parts"),
                r.getInt("part_index"),
                r.getInt("start_inclusive"),
                r.getInt("end_exclusive"),
                r.getString("status"),
                time(r, "assigned_at"),
                time(r, "received_at"),
                r.getObject("sum", Double.class),
                r.getObject("elapsed_ms", Long.class),
                failure(r),
                time(r, "deadline_at"));
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(409, code, message);
    }

    private record Session(
            String instanceId,
            String sessionId,
            String epoch,
            String version,
            String module,
            String moduleVersion,
            OffsetDateTime heartbeat) {}

    private Session sessionRow(String node) {
        return jdbc
                .query(
                        "SELECT * FROM workers WHERE node_id=?",
                        (r, n) ->
                                new Session(
                                        r.getString("instance_id"),
                                        r.getString("session_id"),
                                        r.getString("server_epoch"),
                                        r.getString("worker_version"),
                                        r.getString("module_id"),
                                        r.getString("module_version"),
                                        r.getObject("last_heartbeat_at", OffsetDateTime.class)),
                        node)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private boolean live(Session session) {
        return session.epoch().equals(epoch)
                && !now().isAfter(session.heartbeat().plusSeconds(SESSION_TIMEOUT_SECONDS));
    }

    private Session requireSession(String node, String sessionId) {
        Session session = sessionRow(node);
        if (session == null) throw missing("WORKER");
        if (!session.sessionId().equals(sessionId) || !session.epoch().equals(epoch))
            throw conflict("SESSION_STALE", "Требуется актуальная сессия worker");
        if (!live(session)) throw conflict("SESSION_EXPIRED", "Heartbeat сессии просрочен");
        return session;
    }

    private Assignment slot(String node) {
        return jdbc
                .query(ASSIGNMENT_SQL + " WHERE a.slot_node_id=?", this::assignment, node)
                .stream()
                .findFirst()
                .orElse(null);
    }

    private Worker worker(String node) {
        return jdbc
                .query(
                        "SELECT * FROM workers WHERE node_id=?",
                        (r, n) -> {
                            Session session = sessionRow(node);
                            Assignment slot = slot(node);
                            String state, reason;
                            if (!session.epoch().equals(epoch)) {
                                state = "STALE_SESSION";
                                reason = "SERVER_RESTARTED";
                            } else if (!live(session)) {
                                state = "STALE";
                                reason = "SESSION_EXPIRED";
                            } else if (slot != null) {
                                state = "BUSY";
                                reason =
                                        slot.status().equals("ACTIVE")
                                                ? "BUSY"
                                                : "ASSIGNMENT_ABORTED";
                            } else {
                                state = "IDLE";
                                reason = workerReason(node);
                            }
                            return new Worker(
                                    node,
                                    session.instanceId(),
                                    session.sessionId(),
                                    session.version(),
                                    session.module(),
                                    session.moduleVersion(),
                                    time(r, "registered_at"),
                                    time(r, "last_heartbeat_at"),
                                    state,
                                    slot == null ? null : slot.assignmentId(),
                                    reason,
                                    HEARTBEAT_INTERVAL_SECONDS,
                                    SESSION_TIMEOUT_SECONDS);
                        },
                        node)
                .stream()
                .findFirst()
                .orElseThrow(() -> missing("WORKER"));
    }

    public Items<Worker> workers(int limit) {
        if (limit < 1 || limit > 100) throw TaskContract.bad("limit должен быть 1–100");
        maintain();
        return read.execute(
                tx ->
                        new Items<>(
                                jdbc
                                        .query(
                                                "SELECT node_id FROM workers ORDER BY registered_at"
                                                        + " DESC,node_id LIMIT ?",
                                                (r, n) -> r.getString(1),
                                                limit)
                                        .stream()
                                        .map(this::worker)
                                        .toList()));
    }

    public Worker register(String node, Registration input) {
        return change(
                () -> {
                    nodeExists(node);
                    Session previous = sessionRow(node);
                    if (previous != null && live(previous)) {
                        if (!previous.instanceId().equals(input.instanceId()))
                            throw conflict(
                                    "WORKER_ALREADY_RUNNING",
                                    "На узле уже зарегистрирован живой экземпляр");
                        if (!previous.version().equals(input.workerVersion())
                                || !previous.module().equals(input.moduleId())
                                || !previous.moduleVersion().equals(input.moduleVersion()))
                            throw conflict(
                                    "REGISTRATION_CONFLICT",
                                    "Повтор регистрации изменяет данные экземпляра");
                        return worker(node);
                    }
                    if (slot(node) != null)
                        throw conflict(
                                "WORKER_BUSY",
                                "Предыдущее назначение удерживает слот; требуется обработка отказа"
                                        + " сервером");
                    var at = now();
                    jdbc.update(
                            "MERGE INTO"
                                + " workers(node_id,instance_id,session_id,server_epoch,worker_version,module_id,module_version,registered_at,last_heartbeat_at)"
                                + " KEY(node_id) VALUES(?,?,?,?,?,?,?,?,?)",
                            node,
                            input.instanceId(),
                            id(),
                            epoch,
                            input.workerVersion(),
                            input.moduleId(),
                            input.moduleVersion(),
                            at,
                            at);
                    return worker(node);
                });
    }

    public Worker heartbeat(String node, Heartbeat input) {
        return change(
                () -> {
                    requireSession(node, input.sessionId());
                    Assignment slot = slot(node);
                    if (input.state().equals("IDLE")) {
                        if (slot != null && slot.status().equals("ACTIVE"))
                            throw conflict("WORKER_BUSY", "Активное назначение требует результата");
                        if (slot != null)
                            jdbc.update(
                                    "UPDATE assignments SET slot_node_id=NULL WHERE"
                                            + " assignment_id=?",
                                    slot.assignmentId());
                    } else {
                        Assignment a = findAssignment(input.assignmentId());
                        owner(a, node, input.sessionId());
                        if (slot != null && !slot.assignmentId().equals(a.assignmentId()))
                            throw conflict(
                                    "ASSIGNMENT_MISMATCH",
                                    "Heartbeat относится к другому назначению");
                        // Запоздавший heartbeat после подтверждённого результата не занимает слот
                        // снова.
                        if (slot == null && a.status().equals("ACTIVE"))
                            throw new IllegalStateException("Active assignment without slot");
                    }
                    jdbc.update(
                            "UPDATE workers SET last_heartbeat_at=? WHERE node_id=?", now(), node);
                    return worker(node);
                });
    }

    private Assignment findAssignment(String assignmentId) {
        return jdbc
                .query(ASSIGNMENT_SQL + " WHERE a.assignment_id=?", this::assignment, assignmentId)
                .stream()
                .findFirst()
                .orElseThrow(() -> missing("ASSIGNMENT"));
    }

    private static void owner(Assignment a, String node, String session) {
        if (!a.nodeId().equals(node) || !a.sessionId().equals(session))
            throw conflict("ASSIGNMENT_MISMATCH", "Назначение принадлежит другому узлу или сессии");
    }

    public Assignment claim(String node, String sessionId) {
        return change(
                () -> {
                    Session workerSession = requireSession(node, sessionId);
                    Assignment current = slot(node);
                    if (current != null) {
                        owner(current, node, sessionId);
                        if (!current.status().equals("ACTIVE"))
                            throw conflict(
                                    "ASSIGNMENT_INACTIVE",
                                    "Завершите прежний расчёт и сообщите IDLE");
                        return current;
                    }
                    String head = headJob();
                    if (head == null || resources.reason(node, now()) != null) return null;
                    var candidates =
                            jdbc.query(
                                    "SELECT s.subtask_id,s.job_id FROM jobs j JOIN job_nodes n ON"
                                        + " n.job_id=j.job_id JOIN subtasks s ON s.job_id=j.job_id"
                                        + " WHERE j.job_id=? AND n.node_id=? AND j.module_id=? AND"
                                        + " j.module_version=? AND s.status='PENDING' AND (SELECT"
                                        + " COUNT(*) FROM assignments a WHERE a.job_id=j.job_id AND"
                                        + " a.status='ACTIVE')<j.max_workers ORDER BY s.part_index"
                                        + " LIMIT 1",
                                    (r, n) -> new String[] {r.getString(1), r.getString(2)},
                                    head,
                                    node,
                                    workerSession.module(),
                                    workerSession.moduleVersion());
                    if (candidates.isEmpty()) return null;
                    var part = candidates.getFirst();
                    String assignmentId = id();
                    var at = now();
                    jdbc.update(
                            "INSERT INTO"
                                + " assignments(assignment_id,subtask_id,job_id,node_id,session_id,status,slot_node_id,active_subtask_id,assigned_at,deadline_at)"
                                + " VALUES(?,?,?,?,?,'ACTIVE',?,?,?,?)",
                            assignmentId,
                            part[0],
                            part[1],
                            node,
                            sessionId,
                            node,
                            part[0],
                            at,
                            at.plusSeconds(assignmentTimeoutSeconds));
                    jdbc.update("UPDATE subtasks SET status='RUNNING' WHERE subtask_id=?", part[0]);
                    jdbc.update(
                            "UPDATE jobs SET status='RUNNING',started_at=COALESCE(started_at,?)"
                                    + " WHERE job_id=?",
                            at,
                            part[1]);
                    return findAssignment(assignmentId);
                });
    }

    public Receipt result(String assignmentId, Result input) {
        return change(
                () -> {
                    requireSession(input.nodeId(), input.sessionId());
                    Assignment a = findAssignment(assignmentId);
                    owner(a, input.nodeId(), input.sessionId());
                    if (a.status().equals("SUCCEEDED") || a.status().equals("FAILED")) {
                        if (!a.status().equals(input.status())
                                || !java.util.Objects.equals(a.sum(), input.sum())
                                || !java.util.Objects.equals(a.elapsedMs(), input.elapsedMs())
                                || !java.util.Objects.equals(a.error(), input.error()))
                            throw conflict(
                                    "RESULT_CONFLICT",
                                    "Данные результата отличаются от сохранённых");
                        return new Receipt(assignmentId, a.status(), a.receivedAt());
                    }
                    if (!a.status().equals("ACTIVE"))
                        throw conflict(
                                "ASSIGNMENT_INACTIVE", "Назначение больше не принимает результат");
                    if (!job(a.jobId()).status().equals("RUNNING"))
                        throw conflict("JOB_TERMINAL", "Задача больше не принимает результаты");
                    if (input.sum() != null) {
                        try {
                            new PiIntegral.PartialResult(range(a), input.sum());
                        } catch (IllegalArgumentException e) {
                            throw TaskContract.bad(e.getMessage());
                        }
                    }
                    var at = now();
                    jdbc.update(
                            "UPDATE assignments SET"
                                + " status=?,slot_node_id=NULL,active_subtask_id=NULL,received_at=?,sum=?,elapsed_ms=?,error_code=?,error_message=?"
                                + " WHERE assignment_id=?",
                            input.status(),
                            at,
                            input.sum(),
                            input.elapsedMs(),
                            input.error() == null ? null : input.error().code(),
                            input.error() == null ? null : input.error().message(),
                            assignmentId);
                    jdbc.update(
                            "UPDATE subtasks SET status=? WHERE subtask_id=?",
                            input.status(),
                            a.subtaskId());
                    if (input.status().equals("FAILED")) {
                        failJob(a.jobId(), input.error(), at);
                    } else {
                        jdbc.update(
                                "UPDATE jobs SET completed_parts=completed_parts+1 WHERE job_id=?",
                                a.jobId());
                        Job job = job(a.jobId());
                        if (job.completedParts() == job.parts()) {
                            var results =
                                    job.subtasks().stream()
                                            .map(
                                                    s ->
                                                            new PiIntegral.PartialResult(
                                                                    range(s.assignment()),
                                                                    s.assignment().sum()))
                                            .toList();
                            double value = PiIntegral.aggregate(job.steps(), job.parts(), results);
                            jdbc.update(
                                    "UPDATE jobs SET status='SUCCEEDED',result=?,finished_at=?"
                                            + " WHERE job_id=?",
                                    value,
                                    at,
                                    a.jobId());
                        }
                    }
                    return new Receipt(
                            assignmentId, input.status(), Contract.format(at.toInstant()));
                });
    }

    private static PiIntegral.Range range(Assignment a) {
        return new PiIntegral.Range(a.steps(), a.partIndex(), a.startInclusive(), a.endExclusive());
    }

    private void failJob(String jobId, Failure error, OffsetDateTime at) {
        int changed =
                jdbc.update(
                        "UPDATE jobs SET status='FAILED',finished_at=?,error_code=?,error_message=?"
                            + " WHERE job_id=? AND status IN ('QUEUED','RUNNING')",
                        at,
                        error.code(),
                        error.message(),
                        jobId);
        if (changed == 0) return;
        jdbc.update(
                "UPDATE subtasks SET status='ABORTED' WHERE job_id=? AND status IN"
                        + " ('PENDING','RUNNING')",
                jobId);
        jdbc.update(
                "UPDATE assignments SET status='ABORTED',active_subtask_id=NULL WHERE job_id=? AND"
                        + " status='ACTIVE'",
                jobId);
    }

    private String headJob() {
        return jdbc
                .query(
                        "SELECT job_id FROM jobs WHERE status IN ('QUEUED','RUNNING') ORDER BY"
                            + " sequence_id LIMIT 1",
                        (r, n) -> r.getString(1))
                .stream()
                .findFirst()
                .orElse(null);
    }

    private String workerReason(String node) {
        Session s = sessionRow(node);
        if (s == null) return "WORKER_NOT_REGISTERED";
        if (!s.epoch().equals(epoch)) return "SERVER_RESTARTED";
        if (!live(s)) return "SESSION_EXPIRED";
        if (!s.module().equals(PiIntegral.MODULE_ID)
                || !s.moduleVersion().equals(PiIntegral.MODULE_VERSION)) return "MODULE_MISMATCH";
        Assignment a = slot(node);
        if (a != null) return a.status().equals("ACTIVE") ? "BUSY" : "ASSIGNMENT_ABORTED";
        return resources.reason(node, now());
    }

    private String queueReason(String jobId, String status) {
        if (!status.equals("QUEUED") && !status.equals("RUNNING")) return "JOB_TERMINAL";
        if (!jobId.equals(headJob())) return "OTHER_JOB_ACTIVE";
        int max =
                jdbc.queryForObject(
                        "SELECT max_workers FROM jobs WHERE job_id=?", Integer.class, jobId);
        if (jdbc.queryForObject(
                        "SELECT COUNT(*) FROM assignments WHERE job_id=? AND status='ACTIVE'",
                        Integer.class,
                        jobId)
                >= max) return "MAX_WORKERS";
        if (jdbc.queryForObject(
                        "SELECT COUNT(*) FROM subtasks WHERE job_id=? AND status='PENDING'",
                        Integer.class,
                        jobId)
                == 0) return "RESULTS_PENDING";
        return null;
    }

    private java.util.List<Eligibility> eligibility(String jobId, String status) {
        String queue = queueReason(jobId, status);
        return jdbc.query(
                "SELECT node_id FROM job_nodes WHERE job_id=? ORDER BY node_id",
                (r, n) -> {
                    String node = r.getString(1),
                            reason = queue == null ? workerReason(node) : queue;
                    return new Eligibility(node, reason == null, reason);
                },
                jobId);
    }

    private String waitingReason(String jobId, String status) {
        if (!status.equals("QUEUED") && !status.equals("RUNNING")) return null;
        String reason = queueReason(jobId, status);
        if (reason != null) return reason;
        return eligibility(jobId, status).stream().anyMatch(Eligibility::eligible)
                ? "AWAITING_CLAIM"
                : "NO_ELIGIBLE_WORKERS";
    }
}

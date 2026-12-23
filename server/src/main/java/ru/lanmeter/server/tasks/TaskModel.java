package ru.lanmeter.server.tasks;

import java.util.List;

public final class TaskModel {
    private TaskModel() {}

    public record Items<T>(List<T> items) {}

    public record Module(
            String moduleId,
            String moduleVersion,
            int minSteps,
            int maxSteps,
            int maxParts,
            int maxWorkers) {}

    public record CreateJob(
            String moduleId,
            String moduleVersion,
            int steps,
            int parts,
            int maxWorkers,
            List<String> nodeIds) {}

    public record Failure(String code, String message) {}

    public record Subtask(
            String subtaskId,
            int partIndex,
            int startInclusive,
            int endExclusive,
            String status,
            Assignment assignment) {}

    public record Assignment(
            String assignmentId,
            String jobId,
            String subtaskId,
            String nodeId,
            String sessionId,
            String moduleId,
            String moduleVersion,
            int steps,
            int parts,
            int partIndex,
            int startInclusive,
            int endExclusive,
            String status,
            String assignedAt,
            String receivedAt,
            Double sum,
            Long elapsedMs,
            Failure error,
            String deadlineAt) {}

    public record Eligibility(String nodeId, boolean eligible, String reason) {}

    public record Job(
            String jobId,
            String moduleId,
            String moduleVersion,
            int steps,
            int parts,
            int maxWorkers,
            List<String> nodeIds,
            String status,
            int completedParts,
            String createdAt,
            String startedAt,
            String finishedAt,
            Double result,
            Failure error,
            List<Subtask> subtasks,
            String waitingReason,
            List<Eligibility> eligibility,
            String deadlineAt) {}

    public record Registration(
            String instanceId, String workerVersion, String moduleId, String moduleVersion) {}

    public record Worker(
            String nodeId,
            String instanceId,
            String sessionId,
            String workerVersion,
            String moduleId,
            String moduleVersion,
            String registeredAt,
            String lastHeartbeatAt,
            String state,
            String assignmentId,
            String reason,
            int heartbeatIntervalSeconds,
            int sessionTimeoutSeconds) {}

    public record Heartbeat(String sessionId, String state, String assignmentId) {}

    public record Result(
            String nodeId,
            String sessionId,
            String status,
            Double sum,
            long elapsedMs,
            Failure error) {}

    public record Receipt(String assignmentId, String status, String receivedAt) {}
}

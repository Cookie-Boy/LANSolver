package ru.lanmeter.server.telemetry;

import java.math.BigDecimal;
import java.util.List;

public final class Model {
    private Model() {}

    public record NodeInfo(
            String hostname,
            String os,
            String osVersion,
            String architecture,
            Integer logicalCpuCount,
            String collectorVersion) {}

    public record Cpu(BigDecimal usagePercent, int sampleDurationMs) {}

    public record Memory(Long totalBytes, Long availableBytes, Long freeBytes) {}

    public record Filesystem(
            String mountPoint,
            String device,
            String fsType,
            Long totalBytes,
            Long freeBytes,
            Long availableBytes) {}

    public record Measurement(
            String measurementId,
            String measuredAt,
            Cpu cpu,
            Memory memory,
            List<Filesystem> filesystems) {}

    public record Receipt(String measurementId, String receivedAt) {}

    public record Accepted(boolean created, Receipt receipt) {}

    public record StoredMeasurement(String receivedAt, Measurement measurement) {}

    public record NodeState(
            String nodeId,
            NodeInfo info,
            String registeredAt,
            String lastSourceAddress,
            String lastReceivedAt,
            String freshness,
            StoredMeasurement latest) {}

    public record NodeDetail(String evaluatedAt, long staleAfterSeconds, NodeState node) {}

    public record NodeList(String evaluatedAt, long staleAfterSeconds, List<NodeState> items) {}

    public record History(String nodeId, List<StoredMeasurement> items, String nextCursor) {}
}

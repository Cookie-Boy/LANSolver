package ru.lansolver.worker;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import ru.lansolver.numerics.PiIntegral;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

class WorkerLoopTest {
    @Test
    void lostRegistrationClaimAndResultAreRetriedWithoutRecomputation() throws Exception {
        try (var server = new WorkerFixture();
                var api = server.api()) {
            server.dropRegistration = server.dropClaim = server.dropResult = true;
            AtomicInteger computations = new AtomicInteger();
            try (var running =
                    start(
                            api,
                            r -> {
                                computations.incrementAndGet();
                                return PiIntegral.compute(r);
                            })) {
                await(() -> server.results.get() >= 2);
                assertTrue(server.accepted);
                assertEquals(1, computations.get());
                assertEquals(server.registrations.get(0), server.registrations.get(1));
                assertEquals(server.resultBodies.get(0), server.resultBodies.get(1));
                var body = WorkerApi.JSON.readTree(server.resultBodies.get(0));
                assertEquals("SUCCEEDED", body.path("status").asString());
                assertEquals(
                        PiIntegral.compute(new PiIntegral.Range(1001, 0, 0, 1001)).sum(),
                        body.path("sum").asDouble());
                assertEquals(0, server.badIdle.get());
                running.assertHealthy();
            }
        }
    }

    @Test
    void heartbeatContinuesDuringComputationAndSlotIsNotReleasedEarly() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (var server = new WorkerFixture();
                var api = server.api();
                var running = start(api, blocked(release, server))) {
            try {
                await(() -> server.busyHeartbeats.get() >= 2);
                assertEquals(0, server.results.get());
                assertEquals(0, server.badIdle.get());
            } finally {
                release.countDown();
            }
            await(() -> server.accepted);
            running.assertHealthy();
        }
    }

    @Test
    void staleSessionDiscardsOldResultAndRegistersOnlyAfterCalculationFinishes() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (var server = new WorkerFixture();
                var api = server.api();
                var running = start(api, blocked(release, server))) {
            try {
                await(() -> server.issued);
                server.expire = true;
                await(() -> !server.offer);
                Thread.sleep(100);
                assertEquals(1, server.registers.get());
                assertFalse(server.computeFinished);
            } finally {
                release.countDown();
            }
            await(() -> server.registers.get() >= 2);
            assertEquals(0, server.results.get());
            assertTrue(server.computeFinished);
            running.assertHealthy();
        }
    }

    @Test
    void abortedAssignmentIsHeldUntilComputeStopsAndNeverReportedAsSuccess() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (var server = new WorkerFixture();
                var api = server.api();
                var running = start(api, blocked(release, server))) {
            try {
                await(() -> server.issued);
                server.abort = true;
                server.offer = false;
                await(() -> server.busyHeartbeats.get() >= 2);
                assertEquals(0, server.badIdle.get());
                assertFalse(server.computeFinished);
            } finally {
                release.countDown();
            }
            await(() -> server.computeFinished);
            Thread.sleep(200);
            assertEquals(0, server.results.get());
            assertEquals(0, server.badIdle.get());
            running.assertHealthy();
        }
    }

    @Test
    void computationErrorUsesFailureVariantWithoutSum() throws Exception {
        try (var server = new WorkerFixture();
                var api = server.api();
                var running =
                        start(
                                api,
                                r -> {
                                    throw new IllegalStateException("test");
                                })) {
            await(() -> server.accepted);
            var result = WorkerApi.JSON.readTree(server.resultBodies.get(0));
            assertEquals("FAILED", result.path("status").asString());
            assertEquals("COMPUTATION_FAILED", result.path("error").path("code").asString());
            assertFalse(result.has("sum"));
            running.assertHealthy();
        }
    }

    @Test
    void unavailableResultHasBoundedRetriesAndNeverClaimsNextPart() throws Exception {
        try (var server = new WorkerFixture();
                var api = server.api()) {
            server.unavailableResult = true;
            AtomicInteger computations = new AtomicInteger();
            WorkerLoop loop =
                    new WorkerLoop(
                            api,
                            r -> {
                                computations.incrementAndGet();
                                return PiIntegral.compute(r);
                            },
                            Duration.ofMillis(200),
                            Duration.ofMillis(20));
            try (var running = new Running(loop)) {
                await(() -> running.failure.get() != null);
                assertInstanceOf(java.io.IOException.class, running.failure.get());
                assertTrue(server.results.get() >= 2);
                assertEquals(1, server.claims.get());
                assertEquals(1, computations.get());
                assertFalse(server.accepted);
                assertEquals(1, server.resultBodies.stream().distinct().count());
                assertEquals(
                        "SUCCEEDED",
                        WorkerApi.JSON
                                .readTree(server.resultBodies.get(0))
                                .path("status")
                                .asString());
            }
        }
    }

    @Test
    void inactiveResultDoesNotStopWorkerOrClaimBeforeIdleRelease() throws Exception {
        try (var server = new WorkerFixture();
                var api = server.api()) {
            server.rejectResult = true;
            try (var running =
                    start(
                            api,
                            range -> {
                                var result = PiIntegral.compute(range);
                                server.computeFinished = true;
                                return result;
                            })) {
                await(() -> server.results.get() == 1 && server.claims.get() >= 2);
                assertFalse(server.accepted);
                assertEquals(0, server.badIdle.get());
                running.assertHealthy();
            }
        }
    }

    @Test
    void malformedOrForeignAssignmentNeverReachesNumericalCore() throws Exception {
        for (var mutation :
                java.util.List
                        .<java.util.function.Consumer<tools.jackson.databind.node.ObjectNode>>of(
                                n -> n.put("moduleId", "other"),
                                n -> n.put("sessionId", java.util.UUID.randomUUID().toString()),
                                n -> n.put("nodeId", java.util.UUID.randomUUID().toString()),
                                n -> n.put("steps", 1001.5),
                                n -> n.put("parts", 129),
                                n -> n.put("startInclusive", 1),
                                n -> n.put("endExclusive", 0),
                                n -> n.put("partIndex", 1),
                                n -> n.put("assignmentId", "broken"))) {
            try (var server = new WorkerFixture();
                    var api = server.api()) {
                server.mutateAssignment = mutation;
                AtomicInteger computations = new AtomicInteger();
                try (var running =
                        start(
                                api,
                                r -> {
                                    computations.incrementAndGet();
                                    return PiIntegral.compute(r);
                                })) {
                    await(() -> running.failure.get() != null);
                    assertInstanceOf(IllegalArgumentException.class, running.failure.get());
                    assertEquals(0, computations.get());
                    assertEquals(0, server.results.get());
                }
            }
        }
    }

    @Test
    void stopWaitsForCurrentComputationAndAcknowledgesItWithoutAnotherClaim() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (var server = new WorkerFixture();
                var api = server.api();
                var running = start(api, blocked(release, server))) {
            try {
                await(() -> server.busyHeartbeats.get() >= 1);
                running.loop.requestStop();
                assertTrue(running.thread.isAlive());
                assertFalse(server.computeFinished);
                assertEquals(0, server.badIdle.get());
            } finally {
                release.countDown();
            }
            await(() -> !running.thread.isAlive());
            assertTrue(server.accepted);
            assertEquals(1, server.claims.get());
            running.assertHealthy();
        }
    }

    @Test
    void conflictingUnknownAndForeignResultsAreTerminalWithoutRetry() throws Exception {
        for (String code :
                new String[] {"RESULT_CONFLICT", "ASSIGNMENT_NOT_FOUND", "ASSIGNMENT_MISMATCH"}) {
            try (var server = new WorkerFixture();
                    var api = server.api()) {
                server.rejectResult = true;
                server.resultRejectionCode = code;
                try (var running = start(api, PiIntegral::compute)) {
                    await(() -> running.failure.get() != null);
                    var error = assertInstanceOf(WorkerApi.ApiFailure.class, running.failure.get());
                    assertEquals(code, error.code);
                    assertEquals(1, server.claims.get());
                    assertEquals(1, server.results.get());
                    assertFalse(server.accepted);
                }
            }
        }
    }

    private static Function<PiIntegral.Range, PiIntegral.PartialResult> blocked(
            CountDownLatch release, WorkerFixture server) {
        return range -> {
            try {
                if (!release.await(6, TimeUnit.SECONDS))
                    throw new IllegalStateException("test timeout");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            var result = PiIntegral.compute(range);
            server.computeFinished = true;
            return result;
        };
    }

    private static Running start(
            WorkerApi api, Function<PiIntegral.Range, PiIntegral.PartialResult> compute) {
        return new Running(
                new WorkerLoop(api, compute, Duration.ofSeconds(5), Duration.ofMillis(30)));
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long start = System.nanoTime();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - start > TimeUnit.SECONDS.toNanos(7)) fail("Condition timeout");
            Thread.sleep(10);
        }
    }

    private static final class Running implements AutoCloseable {
        final WorkerLoop loop;
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread thread;

        Running(WorkerLoop loop) {
            this.loop = loop;
            thread =
                    new Thread(
                            () -> {
                                try {
                                    loop.run();
                                } catch (Throwable e) {
                                    failure.set(e);
                                }
                            });
            thread.start();
        }

        void assertHealthy() {
            assertNull(failure.get());
        }

        @Override
        public void close() throws Exception {
            loop.requestStop();
            thread.join(7500);
            assertFalse(thread.isAlive(), "worker did not stop");
        }
    }
}

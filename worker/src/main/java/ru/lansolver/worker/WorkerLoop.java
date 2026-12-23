package ru.lansolver.worker;

import ru.lansolver.numerics.PiIntegral;
import ru.lansolver.worker.WorkerApi.ApiFailure;
import ru.lansolver.worker.WorkerApi.Assignment;
import ru.lansolver.worker.WorkerApi.Session;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Один вычислительный поток; короткие переходы протокола согласованы с heartbeat. */
final class WorkerLoop {
    private final Object protocol = new Object();
    private final WorkerApi api;
    private final Function<PiIntegral.Range, PiIntegral.PartialResult> compute;
    private final long retryMillis;
    private final long pollMillis;
    private final String instanceId = UUID.randomUUID().toString();
    private volatile boolean stopping;
    private Session session;
    private Assignment active;
    private boolean sessionLost;
    private boolean claimUncertain;
    private boolean aborted;
    private boolean idlePending;
    private long lastHeartbeat;
    private long nextHeartbeat;
    private RuntimeException heartbeatFailure;

    WorkerLoop(WorkerApi api) {
        this(api, PiIntegral::compute, Duration.ofSeconds(60), Duration.ofSeconds(1));
    }

    WorkerLoop(
            WorkerApi api,
            Function<PiIntegral.Range, PiIntegral.PartialResult> compute,
            Duration retryWindow,
            Duration poll) {
        this.api = api;
        this.compute = compute;
        retryMillis = retryWindow.toMillis();
        pollMillis = poll.toMillis();
    }

    void requestStop() {
        stopping = true;
    }

    void run() throws IOException, InterruptedException {
        ScheduledExecutorService heartbeat =
                Executors.newSingleThreadScheduledExecutor(
                        r -> new Thread(r, "lansolver-heartbeat"));
        heartbeat.scheduleWithFixedDelay(this::heartbeat, 0, 100, TimeUnit.MILLISECONDS);
        try {
            while (!stopping) {
                boolean register;
                synchronized (protocol) {
                    if (heartbeatFailure != null) throw heartbeatFailure;
                    register = session == null || sessionLost;
                }
                if (register) {
                    register();
                    continue;
                }
                Assignment assignment;
                try {
                    synchronized (protocol) {
                        if (sessionLost) continue;
                        if (idlePending) {
                            assignment = null;
                        } else {
                            // Потерянный claim повторяется; до выяснения назначения IDLE не
                            // посылаем.
                            claimUncertain = true;
                            assignment = api.claim(session);
                            active = assignment;
                            aborted = false;
                            claimUncertain = false;
                        }
                    }
                } catch (ApiFailure e) {
                    if (loseSession(e)) continue;
                    if (!e.retryable()) throw e;
                    log("Сервер временно недоступен при claim: " + e.getMessage());
                    pause();
                    continue;
                } catch (IOException e) {
                    log(e.getMessage() + "; повтор claim без нового расчёта");
                    pause();
                    continue;
                }
                if (assignment == null) {
                    pause();
                    continue;
                }
                calculateAndDeliver(assignment);
            }
        } finally {
            heartbeat.shutdownNow();
            heartbeat.awaitTermination(5, TimeUnit.SECONDS);
            log("Worker остановлен");
        }
    }

    private void register() throws IOException, InterruptedException {
        long start = System.nanoTime();
        while (!stopping) {
            try {
                synchronized (protocol) {
                    if (active != null)
                        throw new IllegalStateException("Нельзя менять сессию во время расчёта");
                    session = api.register(instanceId);
                    sessionLost = claimUncertain = idlePending = aborted = false;
                    lastHeartbeat = System.nanoTime();
                    nextHeartbeat = 0;
                    log("Зарегистрирован instanceId=" + instanceId + " sessionId=" + session.id());
                }
                return;
            } catch (ApiFailure e) {
                if (!e.retryable() && !e.code.equals("WORKER_BUSY")) throw e;
                log("Ожидание регистрации: " + e.getMessage());
            } catch (IOException e) {
                log("Регистрация: " + e.getMessage());
            }
            if (elapsedMillis(start) >= retryMillis)
                throw new IOException(
                        "Регистрация не подтверждена за "
                                + retryMillis
                                + " мс; проверьте сервер и прежний занятый слот");
            pause();
        }
    }

    private void calculateAndDeliver(Assignment assignment)
            throws IOException, InterruptedException {
        log("Расчёт assignmentId=" + assignment.id() + " range=" + assignment.range());
        long start = System.nanoTime();
        Double sum = null;
        String failure = null;
        try {
            PiIntegral.PartialResult result = compute.apply(assignment.range());
            if (result == null || !assignment.range().equals(result.range()))
                throw new IllegalStateException("Результат чужого диапазона");
            sum = result.sum();
        } catch (RuntimeException e) {
            // Сетевые запросы выполняются отдельно и в эту ветвь не попадают.
            failure = "Ошибка расчёта: " + e.getClass().getSimpleName();
            log(failure);
        }
        long elapsed = Math.min(604800000, elapsedMillis(start));
        String body;
        synchronized (protocol) {
            body = api.resultBody(session, sum, elapsed, failure);
        }
        deliver(assignment, body);
        synchronized (protocol) {
            // Здесь вычислительный поток уже завершил работу, даже при отказе сервера.
            active = null;
            aborted = false;
            idlePending = !sessionLost;
            nextHeartbeat = 0;
        }
        // Подтверждаем IDLE сразу: между готовыми частями нет polling-задержки.
        heartbeat();
    }

    private void deliver(Assignment assignment, String body)
            throws IOException, InterruptedException {
        long start = System.nanoTime();
        while (true) {
            synchronized (protocol) {
                if (heartbeatFailure != null) throw heartbeatFailure;
                if (sessionLost || aborted) {
                    log(
                            "Результат отброшен: сессия или назначение устарело, assignmentId="
                                    + assignment.id());
                    return;
                }
                try {
                    api.result(assignment, body);
                    log("Сервер подтвердил результат assignmentId=" + assignment.id());
                    return;
                } catch (ApiFailure e) {
                    if (loseSession(e)) return;
                    if (e.code.equals("ASSIGNMENT_INACTIVE")) {
                        log("Сервер отверг завершённый расчёт: " + e.getMessage());
                        return;
                    }
                    if (!e.retryable()) throw e;
                    log("Повтор того же результата: " + e.getMessage());
                } catch (IOException | IllegalArgumentException e) {
                    // Неполный/неверный receipt также не доказывает принятие результата.
                    log("Подтверждение не получено; повтор того же результата: " + e.getMessage());
                }
            }
            if (stopping || elapsedMillis(start) >= retryMillis) {
                throw new IOException(
                        "Результат assignmentId="
                                + assignment.id()
                                + " не подтверждён; worker не берёт новую часть");
            }
            pause();
        }
    }

    private void heartbeat() {
        synchronized (protocol) {
            if (session == null || sessionLost || heartbeatFailure != null) return;
            long now = System.nanoTime();
            if (TimeUnit.NANOSECONDS.toMillis(now - lastHeartbeat) >= session.timeoutMillis()) {
                sessionLost = true;
                log("Heartbeat не подтверждён в срок; старые назначения больше не отправляются");
                return;
            }
            if (claimUncertain || now < nextHeartbeat) return;
            try {
                String reason = api.heartbeat(session, active == null ? null : active.id());
                lastHeartbeat = System.nanoTime();
                nextHeartbeat =
                        lastHeartbeat + TimeUnit.MILLISECONDS.toNanos(session.intervalMillis());
                idlePending = false;
                if ("ASSIGNMENT_ABORTED".equals(reason) && active != null) {
                    aborted = true;
                    log("Назначение прервано сервером; слот удерживается до завершения расчёта");
                }
            } catch (ApiFailure e) {
                if (!loseSession(e)) {
                    if (!e.retryable()) heartbeatFailure = e;
                    log("Heartbeat: " + e.getMessage());
                }
                nextHeartbeat = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(pollMillis);
            } catch (IOException e) {
                log("Heartbeat: " + e.getMessage());
                nextHeartbeat = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(pollMillis);
            } catch (RuntimeException e) {
                heartbeatFailure = e;
            }
        }
    }

    private boolean loseSession(ApiFailure e) {
        if (!e.sessionLost()) return false;
        synchronized (protocol) {
            sessionLost = true;
            claimUncertain = false;
            log(
                    "Сессия потеряна: "
                            + e.getMessage()
                            + "; регистрация только после завершения локального расчёта");
        }
        return true;
    }

    private void pause() throws InterruptedException {
        Thread.sleep(pollMillis);
    }

    private static long elapsedMillis(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private static void log(String message) {
        System.out.println(Instant.now() + " " + message);
    }
}

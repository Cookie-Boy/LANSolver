package ru.lanmeter.server.tasks;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public final class TaskMaintenance {
    private final TaskStore store;

    public TaskMaintenance(
            TaskStore store,
            @Value("${lansolver.tasks.maintenance-interval-ms:1000}") long interval) {
        if (interval < 100 || interval > 60000)
            throw new IllegalArgumentException("Invalid tasks.maintenance-interval-ms");
        this.store = store;
    }

    @Scheduled(
            fixedDelayString = "${lansolver.tasks.maintenance-interval-ms:1000}",
            initialDelayString = "${lansolver.tasks.maintenance-interval-ms:1000}")
    public void maintain() {
        store.maintain();
    }
}

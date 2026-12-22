package ru.lanmeter.server.telemetry;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;

@Configuration
@EnableScheduling
public class MonitoringConfiguration {
    @Bean
    public Clock monitoringClock() {
        return Clock.systemUTC();
    }

    @Component
    public static final class Retention {
        private final TelemetryStore store;

        public Retention(
                TelemetryStore store, @Value("${lanmeter.cleanup-interval-ms}") long interval) {
            if (interval < 1000 || interval > 86400000)
                throw new IllegalArgumentException("cleanup-interval-ms must be 1000–86400000");
            this.store = store;
        }

        @Scheduled(
                fixedDelayString = "${lanmeter.cleanup-interval-ms}",
                initialDelayString = "${lanmeter.cleanup-interval-ms}")
        public void cleanup() {
            store.cleanup();
        }
    }
}

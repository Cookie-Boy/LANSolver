package ru.lansolver.worker;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

class WorkerConfigTest {
    static final String NODE = "86cb13b8-1856-4ed6-9686-4323e0703dec";
    @TempDir Path temp;

    @Test
    void readsExistingIdentityWithoutChangingIt() throws Exception {
        Path file = temp.resolve("node-id");
        Files.writeString(file, NODE + "\n");
        var config =
                WorkerConfig.parse(
                        new String[] {
                            "--server", "http://localhost:8080/", "--node-id-file", file.toString()
                        });
        assertEquals(NODE, config.nodeId());
        assertEquals(NODE + "\n", Files.readString(file));
        assertEquals(
                config,
                WorkerConfig.parse(
                        new String[] {"--node-id", NODE, "--server", "http://localhost:8080"}));
    }

    @Test
    void rejectsAmbiguousArgumentsAndUnsafeOrInvalidAddresses() {
        for (String[] args :
                new String[][] {
                    {},
                    {"--server"},
                    {"--server", "http://localhost"},
                    {"--server", "http://localhost", "--node-id", NODE, "--node-id-file", "x"},
                    {"--server", "http://localhost", "--node-id", NODE, "--node-id", NODE},
                    {"--server", "http://localhost", "--wat", NODE},
                    {"--server", "http://localhost", "--node-id", NODE.toUpperCase()},
                    {"--server", "http://localhost", "--node-id", "not-uuid"}
                }) {
            assertThrows(IllegalArgumentException.class, () -> WorkerConfig.parse(args));
        }
        for (String address :
                new String[] {
                    "file:///tmp/x",
                    "localhost:8080",
                    "http://localhost/api",
                    "http://a:b@localhost",
                    "http://localhost/#/jobs",
                    "http://localhost/?x=y",
                    "http://localhost:0",
                    "http://localhost:99999"
                }) {
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            WorkerConfig.parse(
                                    new String[] {"--server", address, "--node-id", NODE}));
        }
    }

    @Test
    void rejectsMissingCorruptAndOversizedIdentityFile() throws Exception {
        Path file = temp.resolve("node-id");
        assertThrows(
                java.io.IOException.class,
                () ->
                        WorkerConfig.parse(
                                new String[] {
                                    "--server",
                                    "http://localhost",
                                    "--node-id-file",
                                    file.toString()
                                }));
        for (String text : new String[] {"", "broken", "x".repeat(129)}) {
            Files.writeString(file, text);
            assertThrows(
                    IllegalArgumentException.class,
                    () ->
                            WorkerConfig.parse(
                                    new String[] {
                                        "--server",
                                        "http://localhost",
                                        "--node-id-file",
                                        file.toString()
                                    }));
        }
    }

    @Test
    void lockExcludesDuplicateAndCanBeReacquiredAfterClose() throws Exception {
        try (var first = new NodeLock(temp, NODE)) {
            assertThrows(java.io.IOException.class, () -> new NodeLock(temp, NODE));
            try (var other = new NodeLock(temp, "025cc5fe-35d0-40de-839f-9a5667ec8c45")) {
                assertNotNull(other);
            }
        }
        try (var restarted = new NodeLock(temp, NODE)) {
            assertNotNull(restarted);
        }
    }
}

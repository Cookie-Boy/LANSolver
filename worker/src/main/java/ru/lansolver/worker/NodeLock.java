package ru.lansolver.worker;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

final class NodeLock implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;

    static Path directory() {
        String config =
                System.getenv(
                        System.getProperty("os.name").startsWith("Windows")
                                ? "APPDATA"
                                : "XDG_CONFIG_HOME");
        Path base =
                config == null || config.isBlank()
                        ? Path.of(System.getProperty("user.home"), ".config")
                        : Path.of(config);
        return base.resolve("LANSolver/worker-locks");
    }

    NodeLock(Path directory, String nodeId) throws IOException {
        Files.createDirectories(directory);
        channel =
                FileChannel.open(
                        directory.resolve(WorkerConfig.uuid(nodeId) + ".lock"),
                        StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE);
        FileLock acquired;
        try {
            acquired = channel.tryLock();
        } catch (OverlappingFileLockException e) {
            acquired = null;
        } catch (IOException | RuntimeException e) {
            channel.close();
            throw e;
        }
        if (acquired == null) {
            channel.close();
            throw new IOException("Worker этого nodeId уже запущен (локальная блокировка)");
        }
        lock = acquired;
    }

    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            channel.close();
        }
        // Файл не удаляется: удаление создаёт гонку с новым владельцем блокировки.
    }
}

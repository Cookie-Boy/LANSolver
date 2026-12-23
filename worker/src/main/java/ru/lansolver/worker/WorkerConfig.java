package ru.lansolver.worker;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

record WorkerConfig(URI server, String nodeId) {
    private static final Pattern UUID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");

    static String uuid(String value) {
        if (value == null || !UUID.matcher(value).matches()) {
            throw new IllegalArgumentException("Ожидается lowercase UUID v4");
        }
        return value;
    }

    static WorkerConfig parse(String[] args) throws IOException {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.length; i += 2) {
            if (!java.util.Set.of("--server", "--node-id", "--node-id-file").contains(args[i])
                    || i + 1 == args.length
                    || options.putIfAbsent(args[i], args[i + 1]) != null) {
                throw new IllegalArgumentException(
                        "Неизвестный, повторный аргумент или отсутствующее значение: " + args[i]);
            }
        }
        if (!options.containsKey("--server")
                || options.containsKey("--node-id") == options.containsKey("--node-id-file")) {
            throw new IllegalArgumentException(
                    "Нужны --server и ровно один из --node-id / --node-id-file");
        }
        URI uri = URI.create(options.get("--server"));
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getQuery() != null
                || uri.getFragment() != null
                || !(uri.getPath().isEmpty() || uri.getPath().equals("/"))
                || uri.getPort() == 0
                || uri.getPort() > 65535) {
            throw new IllegalArgumentException(
                    "--server: нужен http(s)://host[:port] без пути, query и credentials");
        }
        String node = options.get("--node-id");
        if (node == null) {
            Path file = Path.of(options.get("--node-id-file"));
            try (var input = Files.newInputStream(file)) {
                byte[] bytes = input.readNBytes(129);
                if (bytes.length > 128) {
                    throw new IllegalArgumentException("Файл nodeId слишком большой");
                }
                node = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).strip();
            }
        }
        return new WorkerConfig(uri.resolve("/"), uuid(node));
    }
}

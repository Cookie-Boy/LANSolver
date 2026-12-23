package ru.lansolver.worker;

public final class WorkerMain {
    private WorkerMain() {}

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.println(
                    "LANSolver worker\n"
                            + "Java 21; collector должен зарегистрировать тот же nodeId.\n"
                            + "java -jar lansolver-worker.jar --server http://localhost:8080"
                            + " --node-id-file /path/to/node-id\n"
                            + "Либо --node-id <lowercase UUID v4> вместо --node-id-file.\n"
                            + "Остановка: Ctrl+C.");
            return;
        }
        if (args.length == 1 && args[0].equals("--version")) {
            System.out.println("LANSolver worker " + WorkerApi.VERSION);
            return;
        }
        try {
            WorkerConfig config = WorkerConfig.parse(args);
            try (NodeLock lock = new NodeLock(NodeLock.directory(), config.nodeId());
                    WorkerApi api = new WorkerApi(config)) {
                WorkerLoop loop = new WorkerLoop(api);
                Thread runner = Thread.currentThread();
                Thread hook =
                        new Thread(
                                () -> {
                                    loop.requestStop();
                                    try {
                                        runner.join(30_000);
                                    } catch (InterruptedException e) {
                                        Thread.currentThread().interrupt();
                                    }
                                },
                                "lansolver-stop");
                Runtime.getRuntime().addShutdownHook(hook);
                try {
                    System.out.println(
                            "LANSolver worker "
                                    + WorkerApi.VERSION
                                    + " server="
                                    + config.server()
                                    + " nodeId="
                                    + config.nodeId());
                    loop.run();
                } finally {
                    try {
                        Runtime.getRuntime().removeShutdownHook(hook);
                    } catch (IllegalStateException ignored) {
                        // JVM уже завершает работу по сигналу.
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("Worker остановлен с ошибкой: " + e.getMessage());
            System.exit(1);
        }
    }
}

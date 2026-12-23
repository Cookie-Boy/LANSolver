"""Ubuntu: настоящий worker JAR + Linux collector + сервер с отдельной H2.

Нужны собранные server/worker JAR и Linux collector, Java 21.
Не использует пользовательский сервер/UUID/БД. Включает один расчёт N=10^9
для проверки независимого heartbeat. Все свои процессы останавливает.
"""

import argparse
import json
import math
import os
import signal
import socket
import subprocess
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument(
        "--java",
        default=(
            str(Path(os.environ["JAVA_HOME"]) / "bin/java")
            if "JAVA_HOME" in os.environ
            else "java"
        ),
    )
    args = parser.parse_args()
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=True)
    if any(out.iterdir()):
        raise SystemExit("Use a new empty output directory")
    artifacts = {
        "server": ROOT / "server/build/libs/lansolver-server.jar",
        "worker": ROOT / "worker/build/libs/lansolver-worker.jar",
        "collector": ROOT / "collector/bin/lansolver-collector-linux-amd64",
    }
    for artifact in artifacts.values():
        if not artifact.is_file():
            raise SystemExit(f"Build first: {artifact}")
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    origin = f"http://127.0.0.1:{port}"
    http = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    processes, streams, evidence = [], [], []
    env = os.environ.copy()
    env.update(
        LANSOLVER_BIND_ADDRESS="127.0.0.1",
        LANSOLVER_PORT=str(port),
        LANSOLVER_DB_URL=f"jdbc:h2:file:{out}/data/lansolver",
        LANSOLVER_DB_USER="sa",
        LANSOLVER_DB_PASSWORD="",
    )
    env["XDG_CONFIG_HOME"] = str(out / "config")
    (out / "tmp").mkdir()
    env["JAVA_TOOL_OPTIONS"] = f"-Djava.io.tmpdir={out}/tmp"

    def request(method, path, body=None, expected=200):
        req = urllib.request.Request(
            origin + path,
            method=method,
            data=json.dumps(body).encode() if body is not None else None,
            headers={"Content-Type": "application/json"},
        )
        try:
            response = http.open(req, timeout=5)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            raw = response.read()
            assert response.status == expected, (method, path, response.status, raw)
        return json.loads(raw)

    def spawn(command, name):
        stream = (out / (name + ".txt")).open("w")
        streams.append(stream)
        process = subprocess.Popen(
            command, cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT
        )
        processes.append(process)
        return process

    def wait_for(predicate, seconds=30):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            assert all(
                p.poll() is None for p in processes
            ), "Child exited: inspect logs"
            try:
                result = predicate()
                if result:
                    return result
            except (OSError, urllib.error.URLError):
                pass
            time.sleep(0.15)
        raise AssertionError("Timed out: inspect logs")

    def stop(process, collector=False):
        if process.poll() is None:
            process.send_signal(signal.SIGINT if collector else signal.SIGTERM)
            try:
                process.wait(timeout=35)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                raise AssertionError("Forced termination")
        processes.remove(process)
        assert process.returncode == (0 if collector else 143), process.returncode

    try:
        server = spawn([args.java, "-jar", str(artifacts["server"])], "server")
        wait_for(lambda: request("GET", "/api/health")["status"] == "UP")
        identity = out / "node-id"
        collector = spawn(
            [
                str(artifacts["collector"]),
                "--server",
                origin,
                "--interval",
                "5s",
                "--state-file",
                str(identity),
            ],
            "collector",
        )
        wait_for(identity.exists)
        node_id = identity.read_text().strip()
        wait_for(
            lambda: any(
                n["nodeId"] == node_id for n in request("GET", "/api/v1/nodes")["items"]
            )
        )
        command = [
            args.java,
            "-jar",
            str(artifacts["worker"]),
            "--server",
            origin,
            "--node-id-file",
            str(identity),
        ]
        worker = spawn(command, "worker")
        wait_for(lambda: request("GET", "/api/v1/workers")["items"])
        duplicate = subprocess.run(
            command, env=env, cwd=ROOT, capture_output=True, text=True, timeout=10
        )
        (out / "duplicate.txt").write_text(duplicate.stdout + duplicate.stderr)
        assert duplicate.returncode == 1 and "уже запущен" in duplicate.stderr

        def create(steps, parts):
            return request(
                "POST",
                "/api/v1/jobs",
                {
                    "moduleId": "pi-midpoint",
                    "moduleVersion": "1",
                    "steps": steps,
                    "parts": parts,
                    "maxWorkers": 1,
                    "nodeIds": [node_id],
                },
                expected=201,
            )

        def completed(job):
            value = request("GET", "/api/v1/jobs/" + job["jobId"])
            assert value["status"] != "FAILED", value
            return value if value["status"] == "SUCCEEDED" else None

        small = wait_for(lambda job=create(1001, 3): completed(job))
        reference = (
            math.fsum(4 / (1 + ((i + 0.5) / 1001) ** 2) for i in range(1001)) / 1001
        )
        assert abs(small["result"] - reference) <= 1e-10
        assert abs(small["result"] - math.pi) < 1e-6
        assert small["completedParts"] == 3
        evidence.append(small)
        long_job = create(1_000_000_000, 1)
        busy_samples = []

        def long_completed():
            job = request("GET", "/api/v1/jobs/" + long_job["jobId"])
            worker_state = request("GET", "/api/v1/workers")["items"][0]
            if job["status"] == "RUNNING":
                busy_samples.append(worker_state)
            assert job["status"] != "FAILED", job
            return job if job["status"] == "SUCCEEDED" else None

        large = wait_for(long_completed, 60)
        assignment = large["subtasks"][0]["assignment"]
        assert any(
            s["state"] == "BUSY"
            and s["assignmentId"] == assignment["assignmentId"]
            and assignment["assignedAt"]
            < s["lastHeartbeatAt"]
            < assignment["receivedAt"]
            for s in busy_samples
        ), busy_samples
        assert abs(large["result"] - math.pi) < 1e-6
        evidence.append(large)
        old_session = request("GET", "/api/v1/workers")["items"][0]["sessionId"]
        stop(server)
        restarted = spawn(
            [args.java, "-jar", str(artifacts["server"])], "server-restarted"
        )
        wait_for(lambda: request("GET", "/api/health")["status"] == "UP")
        assert request("GET", "/api/v1/jobs/" + large["jobId"]) == large
        wait_for(
            lambda: request("GET", "/api/v1/workers")["items"][0]["sessionId"]
            != old_session
        )
        after_restart = wait_for(lambda job=create(10000, 1): completed(job))
        assert abs(after_restart["result"] - math.pi) < 1e-6
        evidence.append(after_restart)
        stop(worker)
        # Серверная живая сессия второго процесса отвергается независимо от локального lock.
        separate_env = dict(env, XDG_CONFIG_HOME=str(out / "other-config"))
        refused = subprocess.run(
            command,
            env=separate_env,
            cwd=ROOT,
            capture_output=True,
            text=True,
            timeout=10,
        )
        (out / "server-duplicate.txt").write_text(refused.stdout + refused.stderr)
        assert refused.returncode == 1 and "WORKER_ALREADY_RUNNING" in refused.stderr
        stop(collector, True)
        stop(restarted)
        summary = {
            "nodeId": node_id,
            "smallDiscreteError": abs(small["result"] - reference),
            "largePiError": abs(large["result"] - math.pi),
            "busyHeartbeatTimes": sorted(
                {s["lastHeartbeatAt"] for s in busy_samples if s["state"] == "BUSY"}
            ),
            "localDuplicateRejected": True,
            "serverDuplicateRejected": True,
            "savedResultSurvivedRestart": True,
            "idleWorkerReregisteredAfterRestart": True,
            "jobs": evidence,
        }
        (out / "summary.json").write_text(
            json.dumps(summary, ensure_ascii=False, indent=2) + "\n"
        )
        print(
            json.dumps(
                {k: v for k, v in summary.items() if k != "jobs"},
                ensure_ascii=False,
                indent=2,
            )
        )
    finally:
        for process in reversed(processes):
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=35)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
        for stream in streams:
            stream.close()


if __name__ == "__main__":
    main()

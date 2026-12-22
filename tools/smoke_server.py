"""Короткая проверка JAR, файловой H2 и Linux-сборщика с перезапуском сервера.

Нужны Java 21 (JAVA_HOME или --java), готовый JAR и бинарник сборщика.
Дочерние процессы останавливаются в finally; --output задаёт новую пустую папку.
"""

import argparse
import copy
import hashlib
import json
import os
import re
import signal
import socket
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def stamp(t):
    return t.isoformat(timespec="milliseconds").replace("+00:00", "Z")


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
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        port = sock.getsockname()[1]
    origin = f"http://127.0.0.1:{port}"
    processes, streams, evidence = [], [], []
    jar = ROOT / "server/build/libs/lansolver-server.jar"
    binary = ROOT / "collector/bin/lansolver-collector-linux-amd64"
    # Локальная проверка не должна зависеть от системного HTTP-прокси.
    http = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def request(
        method,
        path,
        body=None,
        content_type="application/json",
        schema=None,
        expected=200,
    ):
        data = (
            body
            if isinstance(body, bytes)
            else json.dumps(body).encode() if body is not None else None
        )
        req = urllib.request.Request(
            origin + path,
            data=data,
            method=method,
            headers={"Content-Type": content_type},
        )
        try:
            response = http.open(req, timeout=5)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            status, raw = response.status, response.read()
        assert status == expected, (method, path, status, raw)
        value = json.loads(raw)
        if schema:
            evidence.append(
                {
                    "method": method,
                    "path": path,
                    "status": status,
                    "schema": schema,
                    "body": value,
                }
            )
        return value

    def spawn(command, name, env=None):
        stream = (out / name).open("a", encoding="utf-8")
        streams.append(stream)
        process = subprocess.Popen(
            command, cwd=ROOT, env=env, stdout=stream, stderr=subprocess.STDOUT
        )
        processes.append(process)
        return process

    def wait_for(predicate, timeout=25):
        until = time.monotonic() + timeout
        while time.monotonic() < until:
            if any(p.poll() not in (None, 0, 143) for p in processes):
                raise AssertionError("Child failed; inspect output logs")
            try:
                if predicate():
                    return
            except (OSError, urllib.error.URLError):
                pass
            time.sleep(0.15)
        raise AssertionError("Timed out; inspect output logs")

    def stop(process, collector=False):
        if process.poll() is None:
            process.send_signal(signal.SIGINT if collector else signal.SIGTERM)
            try:
                process.wait(timeout=12)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
                raise AssertionError("Forced child termination required")
        assert process.returncode == (0 if collector else 143), process.returncode

    def server(name):
        env = os.environ.copy()
        env.update(
            LANSOLVER_BIND_ADDRESS="127.0.0.1",
            LANSOLVER_PORT=str(port),
            LANSOLVER_DB_URL=f"jdbc:h2:file:{out}/data/lansolver",
            LANSOLVER_DB_USER="sa",
            LANSOLVER_DB_PASSWORD="",
            LANSOLVER_STALE_AFTER_SECONDS="30",
            LANSOLVER_RETENTION_DAYS="7",
            LANSOLVER_CLEANUP_INTERVAL_MS="1000",
        )
        p = spawn([args.java, "-jar", str(jar)], name, env)
        wait_for(lambda: request("GET", "/api/health")["status"] == "UP")
        return p

    try:
        first = server("server-first.txt")
        assert request("GET", "/api/health", schema="Health")["application"] == "LANSolver"
        with http.open(origin + "/", timeout=5) as response:
            html = response.read().decode()
        assert "<title>LANSolver</title>" in html
        asset = re.search(r'src="(/assets/[^" ]+\.js)"', html)
        assert asset, "Bundled UI script missing"
        with http.open(origin + asset.group(1), timeout=5) as response:
            assert b"LANSolver" in response.read()
        assert request("GET", "/api/v1/nodes", schema="NodeList")["items"] == []
        state = out / "node-id"
        collector = spawn(
            [
                str(binary),
                "--server",
                origin,
                "--interval",
                "5s",
                "--state-file",
                str(state),
            ],
            "collector.txt",
        )
        wait_for(lambda: state.exists())
        node_id = state.read_text().strip()
        base = "/api/v1/nodes/" + node_id
        wait_for(
            lambda: any(
                n["nodeId"] == node_id for n in request("GET", "/api/v1/nodes")["items"]
            )
        )
        at = datetime.now(timezone.utc)
        query = urllib.parse.urlencode(
            {
                "from": stamp(at - timedelta(minutes=1)),
                "to": stamp(at + timedelta(hours=1)),
                "limit": 100,
            }
        )
        history = base + "/measurements?" + query
        wait_for(lambda: len(request("GET", history)["items"]) >= 2)
        before = request("GET", history, schema="History")
        detail = request("GET", base, schema="NodeDetail")
        assert detail["node"]["info"]["os"] == "linux"
        registered = detail["node"]["registeredAt"]
        stop(first)
        assert (out / "data/lansolver.mv.db").exists()
        wait_for(lambda: "окно отправки истекло" in (out / "collector.txt").read_text())
        second = server("server-restart.txt")
        restored = request("GET", history, schema="History")
        old = {m["measurement"]["measurementId"]: m for m in before["items"]}
        retained = {m["measurement"]["measurementId"]: m for m in restored["items"]}
        assert all(retained[key] == value for key, value in old.items())
        assert (
            request("GET", base, schema="NodeDetail")["node"]["registeredAt"]
            == registered
        )
        wait_for(
            lambda: len(request("GET", history)["items"]) >= len(before["items"]) + 2
        )
        stop(collector, True)
        final = request("GET", history, schema="History")
        current = request("GET", base, schema="NodeDetail")
        repeat = request(
            "POST",
            base + "/measurements",
            before["items"][0]["measurement"],
            schema="Receipt",
        )
        assert repeat == {
            "measurementId": before["items"][0]["measurement"]["measurementId"],
            "receivedAt": before["items"][0]["receivedAt"],
        }
        assert (
            request("GET", base, schema="NodeDetail")["node"]["lastReceivedAt"]
            == current["node"]["lastReceivedAt"]
        )
        assert len(request("GET", history, schema="History")["items"]) == len(
            final["items"]
        )
        changed = copy.deepcopy(before["items"][0]["measurement"])
        changed["cpu"]["usagePercent"] = 1 if changed["cpu"]["usagePercent"] == 0 else 0
        request("POST", base + "/measurements", changed, schema="Error", expected=409)
        request(
            "GET", "/api/v1/nodes/" + str(uuid.uuid4()), schema="Error", expected=404
        )
        request(
            "GET",
            base
            + "/measurements?"
            + urllib.parse.urlencode({"from": stamp(at), "to": stamp(at), "limit": 0}),
            schema="Error",
            expected=400,
        )
        request(
            "POST",
            base + "/measurements",
            changed,
            content_type="text/plain",
            schema="Error",
            expected=415,
        )
        request(
            "POST", base + "/measurements", b" " * 262145, schema="Error", expected=413
        )
        request("GET", "/api/v1/nodes", schema="NodeList")
        stop(second)
        assert state.read_text().strip() == node_id
        (out / "responses.jsonl").write_text(
            "".join(
                json.dumps(record, ensure_ascii=False) + "\n" for record in evidence
            )
        )
        summary = {
            "nodeId": node_id,
            "os": detail["node"]["info"]["os"],
            "bundledUiAndAssetServed": True,
            "registeredAt": registered,
            "measurementsBeforeRestart": len(before["items"]),
            "measurementsAfterRecovery": len(final["items"]),
            "allOriginalMeasurementsPreserved": True,
            "registeredAtPreserved": True,
            "duplicatePreservedReceivedAtAndFreshness": True,
            "collectorRecoveredAfterOutage": True,
            "fileDatabaseBytes": (out / "data/lansolver.mv.db").stat().st_size,
            "allChildrenStoppedGracefully": True,
            "serverExitCodes": [first.returncode, second.returncode],
            "collectorExitCode": collector.returncode,
            "responsesChecked": len(evidence),
            "jarSha256": hashlib.sha256(jar.read_bytes()).hexdigest(),
            "collectorSha256": hashlib.sha256(binary.read_bytes()).hexdigest(),
        }
        (out / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
        print(json.dumps(summary, indent=2))
    finally:
        for process in reversed(processes):
            if process.poll() is None:
                process.send_signal(signal.SIGTERM)
                try:
                    process.wait(timeout=12)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()
        for stream in streams:
            stream.close()


if __name__ == "__main__":
    main()

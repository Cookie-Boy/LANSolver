"""Проверка OpenAPI, примеров и межполевых ограничений."""

import argparse
import copy
import csv
import json
import math
from datetime import datetime
from pathlib import Path

import yaml
from jsonschema import Draft202012Validator, FormatChecker
from jsonschema.exceptions import ValidationError
from openapi_spec_validator import validate

DOCS = Path(__file__).resolve().parents[1] / "docs"


def load_json(path):
    def reject_constant(value):
        raise ValueError(f"Non-JSON number: {value}")

    return json.loads(path.read_text(encoding="utf-8"), parse_constant=reject_constant)


def timestamp(value):
    return datetime.fromisoformat(value.replace("Z", "+00:00"))


def measurement_rules(value):
    cpu = value["cpu"]["usagePercent"]
    assert cpu is None or math.isfinite(cpu), "CPU must be finite"
    memory = value["memory"]
    total, available, free = (
        memory[k] for k in ("totalBytes", "availableBytes", "freeBytes")
    )
    assert total is None or total > 0, "RAM total must be positive"
    for left, right in ((available, total), (free, total)):
        assert left is None or right is None or left <= right, "RAM ordering"
    filesystems = value["filesystems"]
    if filesystems is not None:
        mounts = [fs["mountPoint"] for fs in filesystems]
        assert len(set(mounts)) == len(mounts), "Duplicate mount point"
        for fs in filesystems:
            total, free, available = (
                fs[k] for k in ("totalBytes", "freeBytes", "availableBytes")
            )
            assert total is None or total > 0, "Filesystem total must be positive"
            for left, right in ((available, free), (free, total), (available, total)):
                assert (
                    left is None or right is None or left <= right
                ), "Filesystem ordering"


def state_rules(value, evaluated_at, stale_after):
    latest = value["latest"]
    if latest is None:
        assert value["lastReceivedAt"] is None and value["freshness"] == "no_data"
    else:
        measurement_rules(latest["measurement"])
        assert value["lastReceivedAt"] == latest["receivedAt"]
        age = (
            timestamp(evaluated_at) - timestamp(latest["receivedAt"])
        ).total_seconds()
        assert value["freshness"] == ("fresh" if age <= stale_after else "stale")


def semantic_rules(name, value):
    if name == "Measurement":
        measurement_rules(value)
    elif name == "NodeDetail":
        state_rules(value["node"], value["evaluatedAt"], value["staleAfterSeconds"])
    elif name == "NodeList":
        for node in value["items"]:
            state_rules(node, value["evaluatedAt"], value["staleAfterSeconds"])
    elif name == "Analysis":
        total = value["totalMeasurements"]
        assert timestamp(value["from"]) < timestamp(value["to"])
        assert (
            timestamp(value["to"]) - timestamp(value["from"])
        ).total_seconds() <= 86400
        assert value["gapCount"] <= max(0, total - 1)
        for name, maximum in [("cpu", 100), ("ramAvailable", 9007199254740991)]:
            metric = value[name]
            known = metric["knownCount"]
            assert known + metric["unknownCount"] == total
            expected = (
                "unavailable"
                if known == 0
                else (
                    "partial"
                    if known < total
                    else "single" if known == 1 else "observed"
                )
            )
            assert metric["status"] == expected
            assert (metric["mean"] is None) == (known == 0)
            if known:
                assert 0 <= metric["mean"] <= maximum
                assert (
                    timestamp(value["from"])
                    <= timestamp(metric["firstReceivedAt"])
                    <= timestamp(metric["lastReceivedAt"])
                    < timestamp(value["to"])
                )
            else:
                assert (
                    metric["firstReceivedAt"] is None
                    and metric["lastReceivedAt"] is None
                )
    elif name == "TaskAssignment":
        assert timestamp(value["deadlineAt"]) > timestamp(value["assignedAt"])
        length = value["endExclusive"] - value["startInclusive"]
        assert 0 <= value["partIndex"] < value["parts"] <= min(value["steps"], 128)
        assert length > 0 and value["endExclusive"] <= value["steps"]
        if value["status"] == "SUCCEEDED":
            assert value["error"] is None and value["receivedAt"] is not None
            assert (
                math.isfinite(value["sum"]) and 2 * length <= value["sum"] <= 4 * length
            )
            assert value["elapsedMs"] is not None
        elif value["status"] == "FAILED":
            assert value["sum"] is None and value["error"] is not None
            assert value["receivedAt"] is not None and value["elapsedMs"] is not None
        else:
            assert all(
                value[key] is None
                for key in ("sum", "error", "receivedAt", "elapsedMs")
            )
    elif name == "TaskJob":
        assert timestamp(value["deadlineAt"]) > timestamp(value["createdAt"])
        assert [e["nodeId"] for e in value["eligibility"]] == value["nodeIds"]
        assert all(e["eligible"] == (e["reason"] is None) for e in value["eligibility"])
        assert (value["waitingReason"] is None) == (
            value["status"] in ("SUCCEEDED", "FAILED")
        )
        assert value["parts"] <= min(value["steps"], 128)
        assert value["maxWorkers"] <= min(2, len(value["nodeIds"]))
        assert value["nodeIds"] == sorted(set(value["nodeIds"]))
        subtasks = value["subtasks"]
        assert len(subtasks) == value["parts"]
        assert [s["partIndex"] for s in subtasks] == list(range(value["parts"]))
        assert subtasks[0]["startInclusive"] == 0
        assert subtasks[-1]["endExclusive"] == value["steps"]
        for left, right in zip(subtasks, subtasks[1:]):
            assert left["endExclusive"] == right["startInclusive"]
        assert value["completedParts"] == sum(
            s["status"] == "SUCCEEDED" for s in subtasks
        )
        for part in subtasks:
            a = part["assignment"]
            if a is None:
                assert part["status"] in ("PENDING", "ABORTED")
            else:
                semantic_rules("TaskAssignment", a)
                assert (
                    a["jobId"] == value["jobId"] and a["subtaskId"] == part["subtaskId"]
                )
                assert a["nodeId"] in value["nodeIds"] and a["steps"] == value["steps"]
                assert a["parts"] == value["parts"]
                for key in ("partIndex", "startInclusive", "endExclusive"):
                    assert a[key] == part[key]
                assert part["status"] == (
                    "RUNNING" if a["status"] == "ACTIVE" else a["status"]
                )
        if value["status"] == "SUCCEEDED":
            assert value["completedParts"] == value["parts"]
            assert value["error"] is None and math.isfinite(value["result"])
            assert value["finishedAt"] is not None
        else:
            assert value["result"] is None
            if value["status"] == "FAILED":
                assert value["error"] is not None and value["finishedAt"] is not None
            else:
                assert value["error"] is None and value["finishedAt"] is None
    elif name in ("TaskJobList", "TaskWorkerList"):
        item_schema = "TaskJob" if name == "TaskJobList" else "TaskWorker"
        for item in value["items"]:
            semantic_rules(item_schema, item)
    elif name == "TaskWorker":
        if value["state"] == "IDLE":
            assert value["assignmentId"] is None
            assert value["reason"] in (
                None,
                "METRICS_MISSING",
                "METRICS_STALE",
                "RAM_UNKNOWN",
                "RAM_INSUFFICIENT",
                "MODULE_MISMATCH",
            )
        if value["state"] == "BUSY":
            assert value["assignmentId"] is not None
            assert value["reason"] in ("BUSY", "ASSIGNMENT_ABORTED")
    elif name == "History":
        keys = []
        for stored in value["items"]:
            measurement_rules(stored["measurement"])
            keys.append(
                (
                    timestamp(stored["receivedAt"]),
                    stored["measurement"]["measurementId"],
                )
            )
        assert keys == sorted(keys) and len(set(keys)) == len(keys)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--generated-dir",
        type=Path,
        help="actual node-info.json and measurement.json from Go test",
    )
    parser.add_argument(
        "--received-jsonl", type=Path, help="actual payload log from test_receiver.py"
    )
    parser.add_argument(
        "--responses-jsonl",
        type=Path,
        help="actual production API responses with schema/body",
    )
    args = parser.parse_args()
    spec = yaml.safe_load((DOCS / "openapi.yaml").read_text(encoding="utf-8"))
    validate(spec, base_uri=(DOCS / "openapi.yaml").as_uri())
    examples = load_json(DOCS / "examples/schemas.json")

    def check(name, value):
        schema = {
            "$ref": "#/components/schemas/" + name,
            "components": spec["components"],
        }
        Draft202012Validator(schema, format_checker=FormatChecker()).validate(value)
        semantic_rules(name, value)

    actual = 0
    if args.generated_dir:
        for filename, schema in [
            ("node-info.json", "NodeInfo"),
            ("measurement.json", "Measurement"),
        ]:
            check(schema, load_json(args.generated_dir / filename))
            actual += 1
    if args.received_jsonl:
        for line in args.received_jsonl.read_text(encoding="utf-8").splitlines():
            record = json.loads(line)
            check("Uuid", record["nodeId"])
            check(
                "NodeInfo" if record["method"] == "PUT" else "Measurement",
                record["payload"],
            )
            actual += 1
    if args.responses_jsonl:
        for line in args.responses_jsonl.read_text(encoding="utf-8").splitlines():
            record = json.loads(line)
            check(record["schema"], record["body"])
            actual += 1
    loaded = {}
    for filename, schema in examples.items():
        value = load_json(DOCS / "examples" / filename)
        example = spec["components"]["examples"][Path(filename).stem]
        assert example["externalValue"] == "./examples/" + filename
        check(schema, value)
        loaded[Path(filename).stem] = value

    # CPU/RAM не дублируются в строках томов; summary подтверждает полноту файла.
    with (DOCS / "examples/history.csv").open(
        encoding="utf-8-sig", newline=""
    ) as source:
        csv_rows = list(csv.DictReader(source))
    assert all(len(row) == 22 and None not in row for row in csv_rows)
    assert csv_rows[-1]["record_type"] == "summary"
    assert sum(row["record_type"] == "measurement" for row in csv_rows) == int(
        csv_rows[-1]["measurement_count"]
    )
    assert sum(row["record_type"] == "filesystem" for row in csv_rows) == int(
        csv_rows[-1]["filesystem_count"]
    )
    assert all(
        not row[field]
        for row in csv_rows
        if row["record_type"] == "filesystem"
        for field in [
            "cpu_usage_percent",
            "ram_total_bytes",
            "ram_available_bytes",
            "ram_free_bytes",
        ]
    )

    for response in spec["components"]["responses"].values():
        check("Error", response["content"]["application/json"]["example"])

    valid = loaded["measurement-linux"]
    mutations = []
    missing = copy.deepcopy(valid)
    del missing["memory"]["availableBytes"]
    mutations.append(missing)
    unknown = copy.deepcopy(valid)
    unknown["unknownMetric"] = 1
    mutations.append(unknown)
    for path, invalid_value in [
        (("cpu", "usagePercent"), 101),
        (("cpu", "usagePercent"), -1),
        (("memory", "availableBytes"), valid["memory"]["totalBytes"] + 1),
        (("memory", "freeBytes"), -1),
        (("memory", "totalBytes"), 2**53),
    ]:
        changed = copy.deepcopy(valid)
        changed[path[0]][path[1]] = invalid_value
        mutations.append(changed)
    duplicate = copy.deepcopy(valid)
    duplicate["filesystems"].append(copy.deepcopy(duplicate["filesystems"][0]))
    mutations.append(duplicate)
    invalid_time = copy.deepcopy(valid)
    invalid_time["measuredAt"] = "2026-12-18T03:00:10+07:00"
    mutations.append(invalid_time)
    for changed in mutations:
        try:
            check("Measurement", changed)
        except (ValidationError, AssertionError):
            pass
        else:
            raise AssertionError("Invalid measurement was accepted")

    unavailable = copy.deepcopy(valid)
    unavailable["cpu"]["usagePercent"] = None
    unavailable["memory"] = dict.fromkeys(unavailable["memory"], None)
    for filesystems in (None, []):
        unavailable["filesystems"] = filesystems
        check("Measurement", unavailable)
    # Available учитывает резервы ОС и не является простой суммой free и кэша.
    reserved = copy.deepcopy(valid)
    reserved["memory"]["availableBytes"] = 0
    check("Measurement", reserved)
    print(
        f"OpenAPI 3.1 valid; {len(examples)} JSON examples; 6 error examples; "
        f"{len(mutations)} invalid measurements rejected; null/empty metrics accepted; {actual} actual payloads validated; CSV example checked."
    )


if __name__ == "__main__":
    main()

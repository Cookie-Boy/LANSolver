"""Сверка скачанного CSV с полной историей API и независимым расчётом средних."""

import argparse
import csv
import json
from decimal import Decimal, localcontext
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import build_opener, ProxyHandler


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--origin", required=True)
    p.add_argument("--csv", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    args = p.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    payload = args.csv.read_bytes()
    assert payload.startswith(b"\xef\xbb\xbf")
    with args.csv.open(encoding="utf-8-sig", newline="") as source:
        rows = list(csv.DictReader(source))
    assert rows[-1]["record_type"] == "summary"
    assert sum(r["record_type"] == "summary" for r in rows) == 1
    summary = rows[-1]
    measurements = [r for r in rows if r["record_type"] == "measurement"]
    volumes = [r for r in rows if r["record_type"] == "filesystem"]
    assert len(measurements) == int(summary["measurement_count"])
    assert len(volumes) == int(summary["filesystem_count"])
    assert all(
        not r[k]
        for r in volumes
        for k in [
            "cpu_usage_percent",
            "ram_total_bytes",
            "ram_available_bytes",
            "ram_free_bytes",
        ]
    )
    assert len({r["measurement_id"] for r in measurements}) == len(measurements)
    opener = build_opener(ProxyHandler({}))
    evidence = []
    base = args.origin + "/api/v1/nodes/" + summary["node_id"]

    def get(path, schema):
        with opener.open(path, timeout=10) as response:
            raw = response.read().decode()
            body = json.loads(raw)
            exact = json.loads(raw, parse_float=Decimal)
        evidence.append({"schema": schema, "body": body})
        return exact

    params = {"from": summary["window_from_utc"], "to": summary["window_to_utc"]}
    analysis = get(base + "/analysis?" + urlencode(params), "Analysis")
    items = []
    cursor = None
    while True:
        q = {**params, "limit": "1000"}
        if cursor:
            q["cursor"] = cursor
        page = get(base + "/measurements?" + urlencode(q), "History")
        items.extend(page["items"])
        cursor = page["nextCursor"]
        if cursor is None:
            break
    assert len(items) == len(measurements) == analysis["totalMeasurements"]
    by_id = {m["measurement_id"]: m for m in measurements}
    for item in items:
        m = item["measurement"]
        row = by_id[m["measurementId"]]
        assert (
            row["received_at_utc"] == item["receivedAt"]
            and row["measured_at_utc"] == m["measuredAt"]
        )
        for column, value in [
            ("cpu_usage_percent", m["cpu"]["usagePercent"]),
            ("ram_available_bytes", m["memory"]["availableBytes"]),
        ]:
            assert (
                (row[column] == "") if value is None else Decimal(row[column]) == value
            )
    expected = {}
    for metric, values in [
        ("cpu", [x["measurement"]["cpu"]["usagePercent"] for x in items]),
        ("ramAvailable", [x["measurement"]["memory"]["availableBytes"] for x in items]),
    ]:
        known = [Decimal(v) for v in values if v is not None]
        with localcontext() as ctx:
            ctx.prec = 50
            mean = sum(known) / len(known) if known else None
        actual = analysis[metric]
        assert actual["knownCount"] == len(known) and actual["unknownCount"] == len(
            values
        ) - len(known)
        if mean is None:
            assert actual["mean"] is None
        else:
            assert abs(Decimal(actual["mean"]) - mean) < Decimal("0.000000000001")
        expected[metric] = {
            "mean": str(mean),
            "known": len(known),
            "unknown": len(values) - len(known),
        }
    (args.output / "downloaded-history.csv").write_bytes(payload)
    (args.output / "analysis-responses.jsonl").write_text(
        "".join(json.dumps(x, ensure_ascii=False) + "\n" for x in evidence)
    )
    result = {
        "browserFile": args.csv.name,
        "window": params,
        "nodeId": summary["node_id"],
        "measurements": len(measurements),
        "filesystemRows": len(volumes),
        "bytes": len(payload),
        "fullCsvMatchesHistory": True,
        "independentMeans": expected,
        "gapCount": analysis["gapCount"],
        "maxGapSeconds": str(analysis["maxGapSeconds"]),
    }
    (args.output / "export-check.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n"
    )
    print(json.dumps(result, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Read-only synthetic traffic statistics. Never a replacement for native checkers."""
import argparse
from collections import Counter
import csv
import hashlib
import json
from pathlib import Path
import sqlite3

SQL = Path(__file__).with_name("latency-join.sql").read_text()


def distribution(values):
    ordered = sorted(values)
    assert ordered, "empty measurement window"
    return dict(samples=len(ordered), min=ordered[0], max=ordered[-1],
                mean=sum(ordered) / len(ordered),
                p50=ordered[(len(ordered) - 1) // 2],
                p95=ordered[(len(ordered) - 1) * 95 // 100],
                histogram=dict(sorted(Counter(ordered).items())))


def latencies(conn, start_stamp):
    groups = {}
    for rid, requester, txn, opcode, start, did, stamp, beat, error in conn.execute(SQL, dict(start_stamp=start_stamp)):
        group = groups.setdefault(rid, dict(start=start, requester=requester, txn=txn, beats=[]))
        assert did is not None, f"request {rid} lacks a data completion"
        assert error == 0, "error samples require separate treatment"
        group["beats"].append((beat, stamp))
    for rid, group in groups.items():
        assert len(group["beats"]) == 2 and {b[0] for b in group["beats"]} == {0, 1}, (rid, group)
    return groups, [max(b[1] for b in g["beats"]) - g["start"] for g in groups.values()]


def analyze(database, profile, resource_csv=None):
    database = Path(database).resolve()
    before = hashlib.sha256(database.read_bytes()).hexdigest()
    with sqlite3.connect(database.as_uri() + "?mode=ro", uri=True) as conn:
        conn.execute("PRAGMA query_only=ON")
        assert conn.execute("PRAGMA integrity_check").fetchone()[0] == "ok"
        ready = conn.execute("SELECT MIN(stamp) FROM L2Resources WHERE ready=1").fetchone()[0]
        assert ready is not None, "resources never became ready"
        all_groups, all_latency = latencies(conn, 0)
        filtered_groups, filtered_latency = latencies(conn, ready)
        assert all_groups and filtered_groups
        end = max(stamp for g in all_groups.values() for _, stamp in g["beats"])
        rows = conn.execute("SELECT stamp,mshrs,writebacks,credits FROM L2Resources WHERE stamp BETWEEN ? AND ? ORDER BY stamp", (ready, end)).fetchall()
        assert rows and len(rows) == end - ready + 1, "resource samples missing from active interval"
        if resource_csv is not None:
            with Path(resource_csv).open("w", newline="") as stream:
                writer = csv.writer(stream)
                writer.writerow(["stamp", "mshrs", "writebacks", "credits"])
                writer.writerows(rows)
        slices = profile["slices"]
        capacities = dict(mshrs=slices * profile["mshrsPerSlice"],
                          writebacks=slices * profile["wbbReservedPerSlice"],
                          credits=(1 << profile["mshrBits"]) * slices + profile["mmioEntries"])
        resources = {}
        for column, name in enumerate(("mshrs", "writebacks", "credits"), 1):
            values = [row[column] for row in rows]
            assert max(values) <= capacities[name], f"{name} exceeds elaborated capacity"
            resources[name] = dict(distribution(values), aggregateCapacity=capacities[name],
                                   cyclesAtAggregateCapacity=sum(v == capacities[name] for v in values))
        request_ops = dict(conn.execute("SELECT message_opcode,COUNT(*) FROM HomeReq WHERE accepted=1 GROUP BY message_opcode"))
        active_request_ops = dict(conn.execute("SELECT message_opcode,COUNT(*) FROM HomeReq WHERE accepted=1 AND stamp BETWEEN ? AND ? GROUP BY message_opcode", (ready, end)))
        retries = conn.execute("SELECT COUNT(*) FROM HomeReq WHERE accepted=1 AND message_allowRetry=0").fetchone()[0]
        prefetch = dict(zip(("train", "issue", "drop", "complete"), conn.execute("SELECT SUM(train_valid),SUM(issue_valid),SUM(drop_valid),SUM(complete_valid) FROM L2Prefetch").fetchone()))
        stalls = {}
        for table in ("CchiReq", "CchiTxDat", "HomeReq"):
            total, stalled = conn.execute(f'SELECT COUNT(*),COALESCE(SUM(accepted=0),0) FROM "{table}" WHERE stamp BETWEEN ? AND ?', (ready, end)).fetchone()
            stalls[table] = dict(validCycles=total, stalledValidCycles=stalled)
        demands = conn.execute("SELECT message_srcID,message_txnID,message_opcode,message_addr,message_size,message_traceTag FROM CchiReq WHERE accepted=1 ORDER BY stamp,id").fetchall()
        assert all(row[2] == 3 and row[4] == 6 for row in demands), "this report supports only the full-line ReadOnce stream fixture"
        assert len(demands) == len(all_groups), "selected latency samples do not cover every demand"
    assert before == hashlib.sha256(database.read_bytes()).hexdigest(), "analysis modified its source database"
    return dict(databaseSha256=before, scope="synthetic-traffic mechanism validation, not system performance",
                latencyMetric="accepted L2 upstream REQ to both accepted CompData beats, in cycles",
                percentileRule="sorted[floor((n-1)*p)], p=0.50/0.95",
                firstResourcesReadyStamp=ready, raw=distribution(all_latency),
                initializationFiltered=distribution(filtered_latency),
                excludedBeforeReady=len(all_groups) - len(filtered_groups),
                warmupROI="not defined; initialization-filtered is not a claim of warmed steady state",
                downstream=dict(allAcceptedRequests=sum(request_ops.values()), byOpcode=request_ops,
                                activeWindowByOpcode=active_request_ops, retryReissues=retries,
                                attribution="read opcodes include demand and prefetch traffic; no unproved per-request origin split"),
                prefetch=prefetch, resources=resources,
                resourceWindow=dict(start=ready, end=end, samples=len(rows),
                                    meaning="ready to final demand completion; excludes terminal storage scans, not PBOP learning"),
                resourceMeaning=dict(mshrs="aggregate live MSHRs", writebacks="aggregate WBF/Snoop upper receive reservations, not all WBB payload slots",
                                     credits="cached unmatched P-credits, not physical L-credit headroom"),
                capacityConclusion="observed aggregate pressure only; per-Slice saturation and representative-load capacity sufficiency are not established",
                stalls=stalls, demandIntent=[list(row) for row in demands])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=Path)
    parser.add_argument("--profile", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=False)
    result = analyze(args.database, json.loads(args.profile.read_text()), args.output / "resources.csv")
    (args.output / "result.json").write_text(json.dumps(result, indent=2) + "\n")
    print(args.output / "result.json")


if __name__ == "__main__":
    main()

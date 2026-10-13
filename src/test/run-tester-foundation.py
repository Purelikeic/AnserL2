#!/usr/bin/env python3
"""Verify shared tester components; this is not DUT architectural acceptance."""
import fcntl
import hashlib
import json
from pathlib import Path
import runpy
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
TESTER = ROOT / "l2-test"
BUILD = ROOT / "build"
TARGETS = ["compactchi-memory-test", "compactchi-home-memory-test",
           "compactchi-config-test", "compactchi-board-test", "compactchi-sequencer-test",
           "compactchi-trace-test", "compactchi-requester-test", "compactchi-eb-home-test",
           "compactchi-lower-snoop-test", "compactchi-victim-test", "compactchi-node-test", "compactchi-node-fuzzer-test", "compactchi-resource-test", "compactchi-directory-test", "compactchi-datastorage-test", "compactchi-forward-node-test", "compactchi-cmo-forward-test", "compactchi-transition-test", "compactchi-transport-test", "compactchi-residency-test", "compactchi-forward-multi-test", "compactchi-prefetch-checker-test", "compactchi-random-actions-checker-test", "compactchi-action-replay-test"]


def tester_digest():
    files = [TESTER / "Makefile"]
    for path in (TESTER / "main").rglob("*"):
        if path.is_file() and "build" not in path.relative_to(TESTER / "main").parts:
            if path.suffix in (".cpp", ".h", ".hpp", ".ini", ".py") or path.name == "CMakeLists.txt":
                files.append(path)
    digest = hashlib.sha256()
    for path in sorted(files):
        digest.update(str(path.relative_to(TESTER)).encode())
        digest.update(b"\0")
        digest.update(path.read_bytes())
    return digest.hexdigest()


def gate_digest():
    digest = hashlib.sha256()
    for path in (ROOT / "Makefile", Path(__file__).resolve()):
        digest.update(str(path.relative_to(ROOT)).encode())
        digest.update(b"\0")
        digest.update(path.read_bytes())
    return digest.hexdigest()


def main():
    BUILD.mkdir(exist_ok=True)
    source_digest = runpy.run_path(str(ROOT / "src/test/run-units.py"))["source_digest"]
    with (BUILD / "verification.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        source = source_digest()
        tester = tester_digest()
        gate = gate_digest()
        state_path = BUILD / "tester-foundation-acceptance.json"
        state = {"scope": "host-only tester components; no DUT acceptance",
                 "state": "running", "sourceDigest": source, "testerDigest": tester,
                 "gateDigest": gate, "results": []}
        state_path.write_text(json.dumps(state, indent=2))
        for target in TARGETS:
            log = BUILD / (target + ".log")
            with log.open("w") as stream:
                result = subprocess.run(["make", "-C", str(TESTER), target,
                    "COMPACTCHI_CHECK_DIR=" + str(BUILD / "compactchi-foundation")],
                    cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
            state["results"].append({"target": target, "exitCode": result.returncode,
                                     "log": str(log)})
            text = log.read_text()
            print(target + ": " + (text.splitlines()[-1] if text.splitlines() else "no output"))
            if result.returncode:
                print(text[-6000:], file=sys.stderr)
                break
        state["sourceUnchanged"] = source == source_digest()
        state["testerUnchanged"] = tester == tester_digest()
        state["gateUnchanged"] = gate == gate_digest()
        passed = (len(state["results"]) == len(TARGETS) and
                  all(r["exitCode"] == 0 for r in state["results"]) and
                  state["sourceUnchanged"] and state["testerUnchanged"] and state["gateUnchanged"])
        state["state"] = "passed" if passed else "failed"
        state_path.write_text(json.dumps(state, indent=2))
        return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())

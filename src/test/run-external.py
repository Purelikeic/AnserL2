#!/usr/bin/env python3
"""Run seeded four-Slice traffic only after exact-source unit acceptance."""
import fcntl
import hashlib
import json
from pathlib import Path
import runpy
import subprocess
import sys

root = Path(__file__).resolve().parents[2]
build = root / "build"
build.mkdir(exist_ok=True)
seeds = sys.argv[1:] or ["42", "7", "12345"]
for seed in seeds:
    if not 0 < int(seed) <= 0xffffffff:
        raise ValueError("seeds must be nonzero 32-bit integers")

unit = runpy.run_path(str(root / "src/test/run-units.py"))
with (build / "verification.lock").open("a") as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    evidence = build / "unit-acceptance.json"
    if not evidence.exists():
        raise SystemExit("Run make unit and resolve the CPL2 alignment audit before global testing.")
    accepted = json.loads(evidence.read_text())
    fingerprint = unit["source_digest"]()
    if accepted.get("state") != "passed" or accepted.get("sourceDigest") != fingerprint:
        raise SystemExit("Unit acceptance is missing or stale for current RTL; run make unit first.")
    tester = root / "l2-test"
    if not (tester / "main/CompactCHI/AnserL2.cpp").exists():
        raise SystemExit("Initialize the adapted l2-test submodule with make init.")
    testerHash = hashlib.sha256()
    for path in (tester / "Makefile", tester / "main/CompactCHI/AnserL2.cpp"):
        testerHash.update(path.read_bytes())
    testerDigest = testerHash.hexdigest()
    commands = [
        ["mill", "anserL2.runMain", "anserl2.Elaborate", "--target-dir", str(build)],
        ["make", "-C", str(tester), "compactchi-build", "THREADS_BUILD=4",
         "DUT_SV=" + str(build / "L2Cache.sv"),
         "COMPACTCHI_OBJ_DIR=" + str(build / "external-sim")],
    ]
    for index, command in enumerate(commands):
        log = build / f"external-gate-{index}.log"
        with log.open("w") as stream:
            result = subprocess.run(command, cwd=root, stdout=stream, stderr=subprocess.STDOUT)
        if result.returncode:
            print(log.read_text()[-12000:], file=sys.stderr)
            raise SystemExit(result.returncode)

    results = []
    for seed in seeds:
        log = build / f"external-seed-{seed}.log"
        with log.open("w") as stream:
            result = subprocess.run([str(build / "external-sim/VL2Cache"), seed], cwd=root,
                                    stdout=stream, stderr=subprocess.STDOUT)
        print(f"seed={seed}: {log.read_text().strip()}")
        results.append({"seed": int(seed), "exitCode": result.returncode, "log": str(log)})
        if result.returncode:
            break
    unchanged = unit["source_digest"]() == fingerprint
    finalTesterHash = hashlib.sha256()
    for path in (tester / "Makefile", tester / "main/CompactCHI/AnserL2.cpp"):
        finalTesterHash.update(path.read_bytes())
    testerUnchanged = finalTesterHash.hexdigest() == testerDigest
    passed = unchanged and testerUnchanged and len(results) == len(seeds) and all(r["exitCode"] == 0 for r in results)
    (build / "global-acceptance.json").write_text(json.dumps({
        "state": "passed" if passed else "failed", "sourceDigest": fingerprint,
        "testerDigest": testerDigest, "testerUnchanged": testerUnchanged,
        "sourceUnchanged": unchanged, "results": results}, indent=2))
    raise SystemExit(0 if passed else 1)

#!/usr/bin/env python3
"""Locked initial DUT-vs-scoreboard read profile; not full alignment acceptance."""
import fcntl
import hashlib
import json
from pathlib import Path
import runpy
import subprocess
import sys
import os

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "build"
TESTER = ROOT / "l2-test"


def runner_hash():
    digest = hashlib.sha256()
    for path in (Path(__file__).resolve(), ROOT / "src/test/run-units.py",
                 ROOT / "src/test/run-tester-foundation.py", ROOT / "Makefile"):
        digest.update(str(path.relative_to(ROOT)).encode())
        digest.update(b"\0")
        digest.update(path.read_bytes())
    return digest.hexdigest()


mode = sys.argv[1] if sys.argv[1:2] in (["--random-read"], ["--lower-snoop"], ["--victim"], ["--node-actions"], ["--configured"], ["--random-actions"]) else None
randomized = mode == "--random-read"
lower_profile = mode == "--lower-snoop"
victim_profile = mode == "--victim"
arguments = sys.argv[2:] if mode else sys.argv[1:]
configuration = Path(os.environ.get("TLTEST_INI", TESTER / "main/CompactCHI/config/cchitest.ini")).resolve()
if not configuration.is_file():
    raise SystemExit("Explicit cchitest.ini fixture missing: " + str(configuration))
seeds = arguments or ["42", "7", "12345", "17", "9999"]
for seed in seeds:
    if not 0 < int(seed) <= 0xffffffff:
        raise ValueError("seeds must be nonzero 32-bit integers")
foundation = runpy.run_path(str(ROOT / "src/test/run-tester-foundation.py"))
scopes = runpy.run_path(str(TESTER / "main/CompactCHI/profile_scopes.py"))["SCOPES"]
source_digest = runpy.run_path(str(ROOT / "src/test/run-units.py"))["source_digest"]
BUILD.mkdir(exist_ok=True)
with (BUILD / "verification.lock").open("a") as lock:
    fcntl.flock(lock, fcntl.LOCK_EX)
    source, tester, gate = source_digest(), foundation["tester_digest"](), foundation["gate_digest"]()
    acceptance_path = BUILD / "tester-foundation-acceptance.json"
    accepted = json.loads(acceptance_path.read_text())
    if (accepted.get("state") != "passed" or accepted.get("sourceDigest") != source or
            accepted.get("testerDigest") != tester or accepted.get("gateDigest") != gate):
        raise SystemExit("Shared tester foundation evidence is missing/stale; run make tester-foundation first.")
    profile = {"--victim": "victim", "--random-read": "random-read", "--lower-snoop": "lower-snoop",
               "--node-actions": "node-actions", "--configured": "configured", "--random-actions": "random-actions"}.get(mode, "deterministic-read")
    ini_digest = hashlib.sha256(configuration.read_bytes()).hexdigest()
    runner_digest = runner_hash()
    state = {"state": "running", "scope": scopes[profile], "profile": profile,
             "runnerDigest": runner_digest, "configuration": str(configuration), "configurationDigest": ini_digest,
             "sourceDigest": source, "testerDigest": tester, "results": []}
    evidence_path = BUILD / (profile + "-acceptance.json")
    evidence_path.write_text(json.dumps(state, indent=2))
    commands = [
        ["mill", "anserL2.runMain", "anserl2.Elaborate", "--debug-observation", "--target-dir", str(BUILD)],
        ["make", "-C", str(TESTER), "compactchi-build", "THREADS_BUILD=4", "TRACE_FORMAT=vcd",
         "DUT_SV=" + str(BUILD / "L2Cache.sv"),
         "COMPACTCHI_OBJ_DIR=" + str(BUILD / "compactchi-native-obj")],
    ]
    failed = False
    for i, command in enumerate(commands):
        log = BUILD / f"deterministic-build-{i}.log"
        with log.open("w") as stream:
            result = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
        if result.returncode:
            print(log.read_text()[-6000:], file=sys.stderr)
            failed = True
            break
    if not failed:
        state["rtlArtifactDigest"] = hashlib.sha256((BUILD / "L2Cache.sv").read_bytes()).hexdigest()
        for seed in seeds:
            log = BUILD / f"{profile}-seed-{seed}.log"
            output = BUILD / ("compactchi-" + (profile if mode else "native"))
            with log.open("w") as stream:
                run = subprocess.run([str(BUILD / "compactchi-native-obj/VL2Cache"), seed, str(output), profile, "-", "-", str(configuration)],
                                     cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
                check_code = None
                mutation_code = None
                if run.returncode == 0:
                    check = subprocess.run([sys.executable, str(TESTER / "main/CompactCHI/check-dut-trace.py"),
                                            str(output / seed), profile], cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
                    check_code = check.returncode
                    if victim_profile and check_code == 0:
                        mutations = subprocess.run([sys.executable, str(TESTER / "main/CompactCHI/check-victim-events.py"),
                                                    str(output / seed)], cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
                        mutation_code = mutations.returncode
            row = {"seed": int(seed), "exitCode": run.returncode, "traceCheckExitCode": check_code,
                   "log": str(log), "canonicalTrace": str(output / seed / "canonical.jsonl"),
                   "waveform": str(output / seed / "waveform.vcd")}
            if victim_profile:
                row["victimCheckerMutationExitCode"] = mutation_code
            if run.returncode == 0 and check_code == 0:
                row["traceEvidence"] = json.loads((output / seed / "trace-evidence.json").read_text())
            state["results"].append(row)
            print(log.read_text().strip())
            if run.returncode or check_code or victim_profile and mutation_code != 0:
                failed = True
                break
    state["sourceUnchanged"] = source_digest() == source
    state["testerUnchanged"] = foundation["tester_digest"]() == tester
    state["foundationGateUnchanged"] = foundation["gate_digest"]() == gate
    state["configurationUnchanged"] = hashlib.sha256(configuration.read_bytes()).hexdigest() == ini_digest
    state["runnerUnchanged"] = runner_hash() == runner_digest
    passed = (not failed and len(state["results"]) == len(seeds) and state["sourceUnchanged"] and
              state["testerUnchanged"] and state["foundationGateUnchanged"] and state["runnerUnchanged"] and state["configurationUnchanged"])
    state["state"] = "passed" if passed else "failed"
    evidence_path.write_text(json.dumps(state, indent=2))
    raise SystemExit(0 if passed else 1)

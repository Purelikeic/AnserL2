#!/usr/bin/env python3
"""Reproduce bounded PBOP ReadOnce evidence without publishing full acceptance."""
import fcntl
import hashlib
import json
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "build"
TESTER = ROOT / "l2-test"
CONFIG = ROOT / "src/test/config/pbop-stream.ini"


def file_digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def fingerprints():
    units = runpy.run_path(str(ROOT / "src/test/run-units.py"))
    foundation = runpy.run_path(str(ROOT / "src/test/run-tester-foundation.py"))
    digest = hashlib.sha256()
    for path in (Path(__file__).resolve(), CONFIG, ROOT / "Makefile",
                 ROOT / "src/test/run-units.py", ROOT / "src/test/run-tester-foundation.py"):
        digest.update(str(path.relative_to(ROOT)).encode() + b"\0" + path.read_bytes())
    return dict(sourceDigest=units["source_digest"](), testerDigest=foundation["tester_digest"](),
                foundationGateDigest=foundation["gate_digest"](), runnerDigest=digest.hexdigest(),
                configurationDigest=file_digest(CONFIG))


def check_evidence(evidence):
    pf = evidence["prefetchEvidence"]
    assert evidence["profile"] == "configured" and evidence["seed"] == 42
    assert evidence["requestCount"] == pf["trainingSamples"] == 1536, "incomplete ReadOnce stream"
    assert pf["issued"] == pf["completed"] and pf["issued"] > 0, "no completed PBOP traffic"
    assert pf["pageCrossingsSuppressed"] > 0 and pf["delayedTrainingDropped"] > 0
    assert pf["s3TrainingDropped"] == 0 and pf["learningPhases"] > 0
    assert pf["trainingCoverage"].startswith("exact coverage of unique first-access ReadOnce")
    assert pf["mutationRejections"] > 0
    storage = evidence["dataStorageEvidence"]
    assert storage["checkedLines"] == 1536 and storage["unknownValidLines"] == 0
    assert storage["waveformAlignedSlots"] == storage["observedSlots"]
    resources = evidence["resourceEvidence"]
    assert resources["terminalEmptyCycles"] >= 20
    assert resources["waveformAlignedSamples"] == resources["samples"]


def main():
    if sys.argv[1:]:
        raise SystemExit("usage: run-pbop-stream.py (fixed seed42 and repository fixture)")
    BUILD.mkdir(exist_ok=True)
    with (BUILD / "verification.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        before = fingerprints()
        accepted = json.loads((BUILD / "tester-foundation-acceptance.json").read_text())
        if (accepted.get("state") != "passed" or
                any(accepted.get(key) != before[key] for key in ("sourceDigest", "testerDigest")) or
                accepted.get("gateDigest") != before["foundationGateDigest"]):
            raise SystemExit("Shared tester foundation evidence is stale; run make tester-foundation first.")
        # Fresh trace/log directory prevents an earlier successful run from satisfying this run.
        run_dir = Path(tempfile.mkdtemp(prefix="pbop-stream-", dir=BUILD))
        output = run_dir / "traces"
        obj = BUILD / "compactchi-pbop-current"
        state = dict(state="running", scope="bounded unique first-access ReadOnce PBOP stream; no full/global acceptance",
                     seed=42, configuration=str(CONFIG), runDirectory=str(run_dir),
                     globalTestRun=False, fullUnitRun=False, results=[], **before)
        record = BUILD / "pbop-stream-acceptance.json"
        record.write_text(json.dumps(state, indent=2) + "\n")
        commands = [
            ("verilog", ["make", "verilog-debug"]),
            ("native-build", ["make", "-C", str(TESTER), "compactchi-build", "THREADS_BUILD=4",
                              "DUT_SV=" + str(BUILD / "L2Cache.sv"), "COMPACTCHI_OBJ_DIR=" + str(obj)]),
            ("stream", [str(obj / "VL2Cache"), "42", str(output), "configured", "-", "-", str(CONFIG)]),
            ("checker", [sys.executable, str(TESTER / "main/CompactCHI/check-dut-trace.py"),
                         str(output / "42"), "configured", "--prefetch-training-coverage"]),
        ]
        try:
            for name, command in commands:
                log = run_dir / (name + ".log")
                print("PBOP " + name + ": " + str(log), flush=True)
                with log.open("w") as stream:
                    result = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
                state["results"].append(dict(gate=name, command=command, exitCode=result.returncode, log=str(log)))
                if result.returncode:
                    raise RuntimeError(name + " failed: " + log.read_text()[-3000:])
            evidence_path = output / "42/trace-evidence.json"
            evidence = json.loads(evidence_path.read_text())
            check_evidence(evidence)
            state.update(traceEvidence=evidence, traceEvidencePath=str(evidence_path),
                         traceEvidenceDigest=file_digest(evidence_path),
                         rtlArtifactDigest=file_digest(BUILD / "L2Cache.sv"),
                         binaryDigest=file_digest(obj / "VL2Cache"))
            after = fingerprints()
            unchanged = {key: value == after[key] for key, value in before.items()}
            state["fingerprintsUnchanged"] = unchanged
            if not all(unchanged.values()):
                raise RuntimeError("verification inputs changed during PBOP stream")
            state["state"] = "passed"
        except (AssertionError, OSError, ValueError, KeyError, RuntimeError) as error:
            state.update(state="failed", error=str(error))
            print(str(error), file=sys.stderr)
        record.write_text(json.dumps(state, indent=2) + "\n")
        print("PBOP " + state["state"] + ": " + str(record), flush=True)
        return 0 if state["state"] == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())

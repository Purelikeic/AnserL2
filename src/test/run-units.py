#!/usr/bin/env python3
"""Serialize ChiselTest acceptance with explicit fast/focused/full scopes."""
import fcntl
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "build"


def source_digest():
    digest = hashlib.sha256()
    files = sorted((ROOT / "src").rglob("*.scala")) + [ROOT / "build.sc"]
    for path in files:
        digest.update(str(path.relative_to(ROOT)).encode())
        digest.update(b"\0")
        digest.update(path.read_bytes())
    return digest.hexdigest()


def runner_digest():
    digest = hashlib.sha256()
    for path in (Path(__file__).resolve(), ROOT / "Makefile"):
        digest.update(str(path.relative_to(ROOT)).encode())
        digest.update(b"\0")
        digest.update(path.read_bytes())
    return digest.hexdigest()


def unit_suites():
    suites = []
    for path in sorted((ROOT / "src/test/scala/anserl2").rglob("*Spec.scala")):
        text = path.read_text()
        package = re.search(r"^package\s+([\w.]+)", text, re.M)
        if package is None:
            raise ValueError("test suite has no package: " + str(path))
        for name in re.findall(r"^class\s+(\w+Spec)\s+extends", text, re.M):
            suites.append(package.group(1) + "." + name)
    return suites


def selectors(all_suites):
    fast_names = {
        "anserl2.MainPipeSpec", "anserl2.MSHRCtlSpec", "anserl2.RequestBufferSpec",
        "anserl2.RequestArbSpec", "anserl2.CCHIRXREQSpec",
        "anserl2.prefetch.PBestOffsetPrefetchSpec",
    }
    focused_names = fast_names | {"anserl2.PrefetchConflictSpec", "anserl2.PrefetchArbitrationSpec",
        "anserl2.CompactChiIdLayoutSpec",
        "anserl2.L2CacheSpec", "anserl2.L2SliceSpec", "anserl2.EvictSpec",
        "anserl2.IndexedTreadleSpec",
    }
    missing = focused_names - set(all_suites)
    if missing:
        raise ValueError("focused suites were not discovered: " + ", ".join(sorted(missing)))
    return {"fast": [s for s in all_suites if s in fast_names],
            "focused": [s for s in all_suites if s in focused_names],
            # Preserve the ordinary complete module/Slice unit boundary.
            "full": [s for s in all_suites if s not in ("anserl2.L2CacheSpec", "anserl2.L2CacheRandomSpec")],
            "project": all_suites}


def parse_scope(args, available):
    if not args:
        return "unit", available["full"], ["full"]
    if args == ["--full"]:
        return "full", available["project"], ["project"]
    if len(args) == 2 and args[0] == "--only" and args[1] in ("fast", "focused", "full"):
        name = args[1]
        return "unit" if name == "full" else "unit-" + name, available[name], [name]
    raise SystemExit("usage: run-units.py [--full | --only fast | --only focused | --only full]")


def main():
    BUILD.mkdir(exist_ok=True)
    all_suites = unit_suites()
    available = selectors(all_suites)
    label, suites, selector = parse_scope(sys.argv[1:], available)
    state_path = BUILD / (label + "-acceptance.json")
    log_path = BUILD / (label + ".log")
    with (BUILD / "verification.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        source = source_digest()
        runner = runner_digest()
        command = ["mill", "anserL2.test.testOnly", *suites]
        scope = {"unit": "complete module/Slice unit gate; top project suites excluded",
                 "full": "complete project gate including L2CacheSpec and L2CacheRandomSpec",
                 "unit-fast": "PBOP component development feedback; no complete unit acceptance",
                 "unit-focused": "PBOP integration gate including the real L2CacheSpec and conflict path"}[label]
        record = {"state": "running", "scope": scope, "selector": selector,
                  "sourceDigest": source, "runnerDigest": runner, "suites": suites,
                  "command": command, "log": str(log_path)}
        state_path.write_text(json.dumps(record, indent=2))
        with log_path.open("w") as stream:
            result = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
        unchanged = source == source_digest()
        runner_unchanged = runner == runner_digest()
        text = re.sub(r"\x1b\[[0-9;]*m", "", log_path.read_text())
        count = re.search(r"Total number of tests run: (\d+)", text)
        passed = result.returncode == 0 and unchanged and runner_unchanged and count is not None
        record.update(state="passed" if passed else "failed", sourceUnchanged=unchanged,
                      runnerUnchanged=runner_unchanged, exitCode=result.returncode,
                      testCount=int(count.group(1)) if count else None)
        state_path.write_text(json.dumps(record, indent=2))
        print(text[-12000:])
        return 0 if passed else (result.returncode or 1)


if __name__ == "__main__":
    raise SystemExit(main())

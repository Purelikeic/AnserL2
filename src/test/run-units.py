#!/usr/bin/env python3
"""Serialize ChiselTest unit acceptance and record the tested source digest."""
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


def unit_suites():
    suites = []
    for path in sorted((ROOT / "src/test/scala/anserl2").rglob("*Spec.scala")):
        text = path.read_text()
        package = re.search(r"^package\s+([\w.]+)", text, re.M)
        if package is None:
            raise ValueError("test suite has no package: " + str(path))
        for name in re.findall(r"^class\s+(\w+Spec)\s+extends", text, re.M):
            if name not in ("L2CacheSpec", "L2CacheRandomSpec"):
                suites.append(package.group(1) + "." + name)
    return suites


def main():
    BUILD.mkdir(exist_ok=True)
    with (BUILD / "verification.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        fingerprint = source_digest()
        full = sys.argv[1:] == ["--full"]
        if sys.argv[1:] and not full:
            raise SystemExit("usage: run-units.py [--full]")
        label = "full-acceptance" if full else "unit-acceptance"
        state = BUILD / (label + ".json")
        log = BUILD / (label + ".log")
        suites = unit_suites()
        if full:
            suites += ["anserl2.L2CacheSpec", "anserl2.L2CacheRandomSpec"]
        command = ["mill", "anserL2.test.test"] if full else ["mill", "anserL2.test.testOnly", *suites]
        state.write_text(json.dumps({"state": "running", "sourceDigest": fingerprint,
                                     "suites": suites, "command": command}, indent=2))
        with log.open("w") as stream:
            result = subprocess.run(command, cwd=ROOT, stdout=stream, stderr=subprocess.STDOUT)
        unchanged = fingerprint == source_digest()
        passed = result.returncode == 0 and unchanged
        text = re.sub(r"\x1b\[[0-9;]*m", "", log.read_text())
        count = re.search(r"Total number of tests run: (\d+)", text)
        state.write_text(json.dumps({"state": "passed" if passed else "failed",
                                     "sourceDigest": fingerprint, "sourceUnchanged": unchanged,
                                     "exitCode": result.returncode, "suites": suites,
                                     "testCount": int(count.group(1)) if count else None,
                                     "log": str(log)}, indent=2))
        print(text[-12000:])
        if not unchanged:
            print("Source changed during unit acceptance; rerun the gate.", file=sys.stderr)
        return 0 if passed else (result.returncode or 1)


if __name__ == "__main__":
    raise SystemExit(main())

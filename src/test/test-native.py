#!/usr/bin/env python3
"""Finite local native acceptance using ChiselDB and independent checkers."""
import argparse
import configparser
import hashlib
import json
from pathlib import Path
import subprocess
import sys

repo = Path(__file__).resolve().parents[2]
tester = repo / "l2-test/main/CompactCHI"


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(command, log):
    with log.open("w") as stream:
        result = subprocess.run(list(map(str, command)), cwd=repo, stdout=stream,
                                stderr=subprocess.STDOUT, timeout=300)
    if result.returncode:
        raise RuntimeError(f"exit {result.returncode}: {log}\n{log.read_text()[-3000:]}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--binary", type=Path, default=repo / "build/native-vcd-obj/VL2Cache")
    parser.add_argument("--output", type=Path, default=repo / "build/native-regression")
    parser.add_argument("--audit", type=Path, default=repo / "build/chiron-log/audit-chiron")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--profiles", nargs="+", default=["deterministic-read", "lower-snoop", "victim", "node-actions", "pbop-stream", "ordered-mmio"])
    args = parser.parse_args()
    args.output = args.output.resolve()
    args.binary = args.binary.resolve()
    args.audit = args.audit.resolve()
    args.output.mkdir(parents=True, exist_ok=False)
    record = args.output / "result.json"
    evidence = dict(passed=False, seed=args.seed, binarySha256=digest(args.binary),
                    auditSha256=digest(args.audit), cases=[])
    record.write_text(json.dumps(evidence, indent=2))
    try:
        for profile in args.profiles:
            output = args.output / profile
            output.mkdir(exist_ok=True)
            root = output / str(args.seed)
            if root.exists():
                raise RuntimeError(f"use a new output directory; evidence already exists: {root}")
            config = configparser.ConfigParser()
            config.read(tester / "config/cchitest.ini")
            mode = profile
            extra = []
            if profile == "ordered-mmio":
                config.read(tester / "config/mmio-ordered.ini")
                mode = "random-actions"
            elif profile == "random-read":
                config["tltest.config"]["core"] = "2"
            elif profile == "random-actions":
                config.read(tester / "config/random-actions.ini")
            elif profile == "pbop-stream":
                mode = "configured"
                config["tltest.config"]["maximum_cycle"] = "90000"
                config["tltest.fuzzer"]["stream.start"] = "4096"
                config["tltest.fuzzer"]["stream.end"] = str(4096 + 1300 * 64)
                for node in config["tltest.sequence"]:
                    config["tltest.sequence"][node] = "passive"
                config["tltest.sequence"]["mode.1"] = "fuzz_stream"
                extra = ["--prefetch-training-coverage"]
            fixture = output / "input.ini"
            with fixture.open("w") as stream:
                config.write(stream)
            run([args.binary, args.seed, output, mode, "-", "-", fixture], output / "run.log")
            run([sys.executable, "-B", tester / "check-dut-trace.py", root, mode, *extra], output / "checker.log")
            run([sys.executable, "-B", tester / "check-chiron.py", args.audit, root / "chi.b"], output / "chiron.json")
            trace = json.loads((root / "trace-evidence.json").read_text())
            if profile == "pbop-stream":
                prefetch = trace["prefetchEvidence"]
                assert prefetch["learningPhases"] > 0 and prefetch["issued"] > 0
                assert prefetch["issued"] == prefetch["completed"]
            evidence["cases"].append(dict(profile=profile, native=json.loads((root / "native-result.json").read_text()),
                                          chiron=json.loads((output / "chiron.json").read_text()),
                                          traceEvidence=str(root / "trace-evidence.json")))
            record.write_text(json.dumps(evidence, indent=2))
            print(profile + ": passed", flush=True)
        baseline = args.output / "deterministic-read" / str(args.seed)
        if baseline.exists():
            run([sys.executable, "-B", tester / "SQLiteEvidenceTest.py", baseline], args.output / "sqlite-mutations.json")
            negative = args.output / "board-mutation"
            negative.mkdir()
            command = [str(args.binary), str(args.seed), str(negative), "deterministic-read", "-", "data-error", str(baseline / "cchitest.ini")]
            with (negative / "run.log").open("w") as stream:
                result = subprocess.run(command, cwd=repo, stdout=stream, stderr=subprocess.STDOUT, timeout=300)
            assert result.returncode != 0 and "architectural read data mismatch" in (negative / "run.log").read_text(), "independent online board missed mutation"
            evidence["boardMutationRejected"] = True
        assert digest(args.binary) == evidence["binarySha256"], "native binary changed during acceptance"
        evidence["passed"] = True
    except Exception as error:
        evidence["failure"] = str(error)
        raise
    finally:
        record.write_text(json.dumps(evidence, indent=2) + "\n")
    print(record)


if __name__ == "__main__":
    main()

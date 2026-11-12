#!/usr/bin/env python3
"""One-seed paired PBOP mechanism validation. Not workload or Core performance."""
import argparse
import configparser
import hashlib
import json
import os
from pathlib import Path
import runpy
import shutil
import subprocess
import time

repo = Path(__file__).resolve().parents[2]
tester = repo / "l2-test/main/CompactCHI"


def digest(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


def git(path, *args):
    return subprocess.check_output(["git", "-C", str(path), *args], text=True).strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--config", type=Path, default=repo / "src/test/config/pbop-stream.ini")
    parser.add_argument("--audit", type=Path, default=repo / "build/chiron-log/audit-chiron")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--threads", type=int, default=4)
    args = parser.parse_args()
    output, config, audit = args.output.resolve(), args.config.resolve(), args.audit.resolve()
    assert not git(repo, "status", "--porcelain"), "run committed sources, not a dirty DUT tree"
    assert not git(repo / "l2-test", "status", "--porcelain"), "run committed tester sources"
    output.mkdir(parents=True, exist_ok=False)
    fixture = output / "input.ini"
    shutil.copy2(config, fixture)
    ini = configparser.ConfigParser()
    ini.read(fixture)
    start = ini.getint("tltest.fuzzer", "stream.start")
    end = ini.getint("tltest.fuzzer", "stream.end")
    step = ini.getint("tltest.fuzzer", "stream.step")
    assert step == 64 and start < end and (end - start) % step == 0
    expected_addresses = list(range(start, end, step))
    sources = [p for p in repo.joinpath("src").rglob("*") if p.is_file() and p.suffix in (".scala", ".py", ".sql", ".ini", ".cpp")]
    sources += [repo / "build.sc", repo / "Makefile", repo / ".mill-version"]
    record = dict(passed=False, scope="synthetic-traffic mechanism validation only", seed=args.seed,
                  dutCommit=git(repo, "rev-parse", "HEAD"), testerCommit=git(repo / "l2-test", "rev-parse", "HEAD"),
                  configSha256=digest(fixture), auditSha256=None, expectedDemands=len(expected_addresses),
                  sourceHashes={str(p.relative_to(repo)): digest(p) for p in sources}, commands=[], arms={})

    def save():
        (output / "result.json").write_text(json.dumps(record, indent=2) + "\n")

    def run(command, log, timeout=600):
        started = time.monotonic()
        with log.open("w") as stream:
            result = subprocess.run(list(map(str, command)), cwd=repo, env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"),
                                    stdout=stream, stderr=subprocess.STDOUT, timeout=timeout)
        record["commands"].append(dict(argv=list(map(str, command)), log=str(log), exitCode=result.returncode,
                                       elapsedSeconds=time.monotonic() - started))
        save()
        if result.returncode:
            raise RuntimeError(f"exit {result.returncode}: {log}\n{log.read_text()[-3000:]}")

    stats = runpy.run_path(str(repo / "src/test/native-mechanism-stats.py"))
    save()
    try:
        assert audit.name == "audit-chiron", "audit path must name audit-chiron"
        run(["make", "-C", "l2-test", "compactchi-chiron-build", f"CHIRON_AUDIT_DIR={audit.parent}"], output / "audit-build.log")
        record["auditSha256"] = digest(audit)
        save()
        for mode, enabled in (("on", True), ("off", False)):
            arm = output / mode
            arm.mkdir()
            rtl, obj, native_output = arm / "rtl", arm / "obj", arm / "native"
            command = ["mill", "anserL2.test.runMain", "anserl2.EmitNativeTestTop", rtl, "--clog"]
            if not enabled:
                command.append("--no-pbop")
            run(command, arm / "elaborate.log")
            profile = json.loads((rtl / "native-profile.json").read_text())
            assert profile["pbopEnabled"] == enabled
            run(["make", "-C", "l2-test", "compactchi-build", "TRACE_FORMAT=vcd", f"THREADS_BUILD={args.threads}",
                 f"DUT_SV={rtl}/NativeTestTop.sv", f"COMPACTCHI_OBJ_DIR={obj}"], arm / "build.log", 1800)
            binary = obj / "VL2Cache"
            binary_sha = digest(binary)
            run([binary, args.seed, native_output, "configured", "-", "-", fixture], arm / "native.log")
            root = native_output / str(args.seed)
            extra = "--prefetch-training-coverage" if enabled else "--prefetch-disabled"
            run(["python3", "-B", tester / "check-dut-trace.py", root, "configured", extra], arm / "checker.log")
            run(["python3", "-B", tester / "check-chiron.py", audit, root / "chi.b"], arm / "chiron.json")
            native = json.loads((root / "native-result.json").read_text())
            chiron = json.loads((arm / "chiron.json").read_text())
            assert native["state"] == "finished" and not native["timeout"]
            assert chiron["passed"] and chiron["baseline"]["inflight"] == 0 and chiron["mutationRejected"]
            trace = json.loads((root / "trace-evidence.json").read_text())
            pf = trace["prefetchEvidence"]
            if enabled:
                assert pf["learningPhases"] > 0 and pf["issued"] > 0 and pf["issued"] == pf["completed"]
            else:
                assert all(pf[name] == 0 for name in ("trainingSamples", "issued", "completed", "dropped"))
                assert pf["mutationRejections"] == 6
            report = stats["analyze"](root / "events.sqlite", profile, arm / "resources.csv")
            assert len(report["demandIntent"]) == len(expected_addresses)
            assert [r[3] for r in report["demandIntent"]] == expected_addresses
            assert report["prefetch"]["issue"] == pf["issued"]
            assert report["prefetch"]["complete"] == pf["completed"]
            negative_log = arm / "board-mutation.log"
            with negative_log.open("w") as stream:
                negative = subprocess.run([str(binary), str(args.seed), str(arm / "board-mutation"), "configured", "-", "data-error", str(fixture)],
                                          cwd=repo, stdout=stream, stderr=subprocess.STDOUT, timeout=300)
            assert negative.returncode != 0 and "architectural read data mismatch" in negative_log.read_text(), "online board missed changed data"
            assert digest(binary) == binary_sha and digest(fixture) == record["configSha256"]
            record["arms"][mode] = dict(profile=profile, binarySha256=binary_sha, native=native,
                                        chiron=chiron, boardMutationRejected=True, stats=report,
                                        correctnessEvidence=str(root / "trace-evidence.json"))
            save()
            print(mode + ": independent checks and statistics passed", flush=True)
        on, off = (record["arms"][mode] for mode in ("on", "off"))
        assert on["stats"]["demandIntent"] == off["stats"]["demandIntent"], "demand identities changed between arms"
        on_profile, off_profile = (dict(arm["profile"]) for arm in (on, off))
        on_profile.pop("pbopEnabled"); off_profile.pop("pbopEnabled")
        assert on_profile == off_profile
        record["comparison"] = dict(sameDemandIntent=True, sameConfig=True, sameGeometry=True,
                                    timing="closed-loop requester: accepted cycle schedules differ; same seed and Home/ready policies, not cycle-identical replay",
                                    validClaim="PBOP on/off under this synthetic sequential ReadOnce fixture only",
                                    notClaimed="Core IPC, representative workload speedup, warmed steady state or universal capacity sufficiency")
        record["sourceUnchanged"] = all(digest(repo / p) == h for p, h in record["sourceHashes"].items())
        assert record["sourceUnchanged"] and git(repo, "rev-parse", "HEAD") == record["dutCommit"]
        assert git(repo / "l2-test", "rev-parse", "HEAD") == record["testerCommit"]
        assert not git(repo, "status", "--porcelain") and not git(repo / "l2-test", "status", "--porcelain")
        record["passed"] = True
    except Exception as error:
        record["failure"] = str(error)
        raise
    finally:
        save()
    print(output / "result.json")


if __name__ == "__main__":
    main()

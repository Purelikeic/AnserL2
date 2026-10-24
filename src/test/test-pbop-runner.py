#!/usr/bin/env python3
"""PBOP evidence gates and artifact isolation, without Mill/native execution."""
import contextlib
import copy
import importlib.util
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("pbop_runner", Path(__file__).with_name("run-pbop-stream.py"))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)
GOOD = dict(profile="configured", seed=42, requestCount=1536,
    prefetchEvidence=dict(trainingSamples=1536, issued=294, completed=294,
        pageCrossingsSuppressed=102, delayedTrainingDropped=138, s3TrainingDropped=0,
        learningPhases=1, trainingCoverage="exact coverage of unique first-access ReadOnce",
        mutationRejections=12),
    dataStorageEvidence=dict(checkedLines=1536, unknownValidLines=0, observedSlots=2048, waveformAlignedSlots=2048),
    resourceEvidence=dict(terminalEmptyCycles=20, samples=35160, waveformAlignedSamples=35160))


class PBOPRunnerTest(unittest.TestCase):
    def test_nonvacuous_coverage_and_storage_requirements(self):
        runner.check_evidence(GOOD)
        for section, field, value in (
            ("prefetchEvidence", "issued", 0), ("prefetchEvidence", "completed", 293),
            ("prefetchEvidence", "trainingSamples", 1535), ("prefetchEvidence", "pageCrossingsSuppressed", 0),
            ("prefetchEvidence", "delayedTrainingDropped", 0), ("prefetchEvidence", "s3TrainingDropped", 1),
            ("prefetchEvidence", "trainingCoverage", "observed-training-only"),
            ("dataStorageEvidence", "checkedLines", 1535), ("dataStorageEvidence", "unknownValidLines", 1),
            ("resourceEvidence", "terminalEmptyCycles", 19), ("resourceEvidence", "waveformAlignedSamples", 0)):
            with self.subTest(field=field):
                changed = copy.deepcopy(GOOD)
                changed[section][field] = value
                with self.assertRaises(AssertionError):
                    runner.check_evidence(changed)

    def run_fake(self, build, fail_at=None, write_evidence=True, stale=False, changed=False):
        before = runner.fingerprints()
        foundation = dict(state="passed", sourceDigest=before["sourceDigest"],
                          testerDigest=before["testerDigest"], gateDigest=before["foundationGateDigest"])
        if stale:
            foundation["gateDigest"] = "stale"
        (build / "tester-foundation-acceptance.json").write_text(json.dumps(foundation))
        calls = []

        def simulate(command, cwd, stdout, stderr):
            calls.append(command)
            if len(calls) == 1:
                (build / "L2Cache.sv").write_text("mock RTL")
                obj = build / "compactchi-pbop-current"
                obj.mkdir(exist_ok=True)
                (obj / "VL2Cache").write_text("mock binary")
            if len(calls) == 4 and write_evidence:
                target = Path(command[2]) / "trace-evidence.json"
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_text(json.dumps(GOOD))
            return subprocess.CompletedProcess(command, 1 if len(calls) == fail_at else 0)

        after = dict(before, runnerDigest="changed") if changed else before
        with patch.object(runner, "BUILD", build), patch.object(sys, "argv", ["run-pbop-stream.py"]), \
             patch.object(runner, "fingerprints", side_effect=[before, after]), \
             patch.object(runner.subprocess, "run", side_effect=simulate), \
             contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            result = runner.main()
        return result, calls, json.loads((build / "pbop-stream-acceptance.json").read_text())

    def test_success_preserves_full_artifacts_and_uses_fresh_traces(self):
        with tempfile.TemporaryDirectory() as directory:
            build = Path(directory)
            for name in ("unit-acceptance.json", "pbop-boundary-acceptance.json", "global-acceptance.json"):
                (build / name).write_text("historical fingerprint")
            first = self.run_fake(build)
            second = self.run_fake(build)
            self.assertEqual(first[0], 0)
            self.assertEqual(second[0], 0)
            self.assertNotEqual(first[2]["runDirectory"], second[2]["runDirectory"])
            self.assertIn("--prefetch-training-coverage", second[1][-1])
            self.assertEqual(second[1][0], ["make", "verilog-debug"])
            self.assertEqual(second[2]["state"], "passed")
            self.assertTrue(all(second[2]["fingerprintsUnchanged"].values()))
            for name in ("unit-acceptance.json", "pbop-boundary-acceptance.json", "global-acceptance.json"):
                self.assertEqual((build / name).read_text(), "historical fingerprint")

    def test_stale_foundation_launches_nothing(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(SystemExit, "foundation evidence is stale"):
                self.run_fake(Path(directory), stale=True)

    def test_failed_native_stops_before_checker(self):
        with tempfile.TemporaryDirectory() as directory:
            result, calls, record = self.run_fake(Path(directory), fail_at=3)
            self.assertEqual(result, 1)
            self.assertEqual(len(calls), 3)
            self.assertEqual(record["state"], "failed")

    def test_missing_new_evidence_and_changed_fingerprint_fail(self):
        for options in (dict(write_evidence=False), dict(changed=True)):
            with self.subTest(options=options), tempfile.TemporaryDirectory() as directory:
                result, _, record = self.run_fake(Path(directory), **options)
                self.assertEqual(result, 1)
                self.assertEqual(record["state"], "failed")


if __name__ == "__main__":
    unittest.main()

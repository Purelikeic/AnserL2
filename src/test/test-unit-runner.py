#!/usr/bin/env python3
"""Check unit scope/artifact isolation without launching Mill or touching build/."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("unit_runner", Path(__file__).with_name("run-units.py"))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


class UnitRunnerTest(unittest.TestCase):
    def test_top_suite_discovery_and_scope_boundaries(self):
        available = runner.selectors(runner.unit_suites())
        self.assertIn("anserl2.L2CacheSpec", available["focused"])
        self.assertIn("anserl2.PrefetchConflictSpec", available["focused"])
        self.assertIn("anserl2.PrefetchArbitrationSpec", available["focused"])
        self.assertIn("anserl2.CompactChiIdLayoutSpec", available["focused"])
        self.assertNotIn("anserl2.PrefetchArbitrationSpec", available["fast"])
        self.assertNotIn("anserl2.L2CacheSpec", available["fast"])
        self.assertNotIn("anserl2.PrefetchConflictSpec", available["fast"])
        self.assertNotIn("anserl2.L2CacheSpec", available["full"])
        self.assertIn("anserl2.L2CacheSpec", available["project"])
        self.assertIn("anserl2.L2CacheRandomSpec", available["project"])
        self.assertEqual(runner.parse_scope(["--only", "full"], available)[0], "unit")
        self.assertEqual(runner.parse_scope(["--full"], available)[1], available["project"])

    def test_missing_focused_suite_is_rejected(self):
        suites = [s for s in runner.unit_suites() if s != "anserl2.L2CacheSpec"]
        with self.assertRaises(ValueError):
            runner.selectors(suites)

    @staticmethod
    def run_in(build, arguments, code=0, summary=True):
        def simulate(command, cwd, stdout, stderr):
            if summary:
                stdout.write("Total number of tests run: 3\nAll tests passed.\n")
            return subprocess.CompletedProcess(command, code)
        with patch.object(runner, "BUILD", build), patch.object(sys, "argv", ["run-units.py", *arguments]), \
             patch.object(runner.subprocess, "run", side_effect=simulate), contextlib.redirect_stdout(io.StringIO()):
            return runner.main()

    def test_fast_and_focused_preserve_complete_unit_artifact(self):
        with tempfile.TemporaryDirectory() as directory:
            build = Path(directory)
            complete = build / "unit-acceptance.json"
            complete.write_text("previous complete unit evidence\n")
            for name in ("fast", "focused"):
                self.assertEqual(self.run_in(build, ["--only", name]), 0)
                self.assertEqual(complete.read_text(), "previous complete unit evidence\n")
                record = json.loads((build / ("unit-" + name + "-acceptance.json")).read_text())
                self.assertEqual(record["selector"], [name])
                self.assertTrue(record["scope"])
                self.assertTrue(record["sourceUnchanged"] and record["runnerUnchanged"])
                self.assertEqual(record["testCount"], 3)
                self.assertEqual(record["exitCode"], 0)
                self.assertEqual(record["sourceDigest"], runner.source_digest())
                self.assertEqual(record["runnerDigest"], runner.runner_digest())

    def test_missing_test_count_cannot_publish_pass(self):
        with tempfile.TemporaryDirectory() as directory:
            build = Path(directory)
            self.assertNotEqual(self.run_in(build, ["--only", "fast"], summary=False), 0)
            self.assertEqual(json.loads((build / "unit-fast-acceptance.json").read_text())["state"], "failed")

    def test_nonzero_mill_exit_cannot_publish_pass(self):
        with tempfile.TemporaryDirectory() as directory:
            build = Path(directory)
            self.assertNotEqual(self.run_in(build, ["--only", "fast"], code=1), 0)
            record = json.loads((build / "unit-fast-acceptance.json").read_text())
            self.assertEqual(record["state"], "failed")
            self.assertEqual(record["exitCode"], 1)


if __name__ == "__main__":
    unittest.main()

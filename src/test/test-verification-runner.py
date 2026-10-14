#!/usr/bin/env python3
"""PASS contract negatives: incomplete, failed, skipped and stale runs must fail."""
import copy
import importlib.util
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

sys.dont_write_bytecode = True

spec=importlib.util.spec_from_file_location('verification',Path(__file__).with_name('run-verification.py'))
v=importlib.util.module_from_spec(spec);spec.loader.exec_module(v)


class ResultContract(unittest.TestCase):
    def setUp(self):
        self.required=['native','checker','stress']
        self.rows=[dict(name=n,state='passed',exitCode=0) for n in self.required]
    def test_complete_run(self):
        self.assertTrue(v.qualified(self.rows,self.required,{'source':True,'binary':True}))
    def test_missing_checker(self):
        self.assertFalse(v.qualified(self.rows[:1]+self.rows[2:],self.required,{'source':True}))
    def test_duplicate_gate(self):
        self.assertFalse(v.qualified(self.rows+[self.rows[0]],self.required,{'source':True}))
    def test_nonzero_and_guard_exit_are_not_pass(self):
        for code in (1,2,-6):
            rows=copy.deepcopy(self.rows); rows[1]['exitCode']=code
            self.assertFalse(v.qualified(rows,self.required,{'source':True}))
    def test_running_timeout_and_skipped_are_not_pass(self):
        for status in ('running','timeout','skipped','failed'):
            rows=copy.deepcopy(self.rows);rows[2]['state']=status
            self.assertFalse(v.qualified(rows,self.required,{'source':True}))
    def test_changed_or_absent_fingerprint(self):
        self.assertFalse(v.qualified(self.rows,self.required,{'source':True,'tester':False}))
        self.assertFalse(v.qualified(self.rows,self.required,{}))
    def test_no_activity_is_not_pressure_pass(self):
        evidence={p:[dict(resourceMaxima=dict(mshrs=0,responses=0,writebacks=0),perNodePeakOutstanding={'0':1})] for p in v.PATTERNS}
        with self.assertRaises(AssertionError):v.pressure_coverage(evidence)
    def test_real_timeout_does_not_return_success(self):
        with tempfile.TemporaryFile(mode='w+') as log:
            with self.assertRaises(subprocess.TimeoutExpired):
                v.execute([sys.executable,'-c','import time; time.sleep(5)'],log,0.05)
    def test_missing_pressure_pattern(self):
        with self.assertRaises(AssertionError):v.pressure_coverage({'stream':[]})


if __name__=='__main__':unittest.main()

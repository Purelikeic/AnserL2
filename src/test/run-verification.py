#!/usr/bin/env python3
"""Supported-profile verification: sustained pressure + boundaries + endpoints; final PASS/FAIL."""
import argparse
import configparser
import fcntl
import hashlib
import json
import os
import signal
from pathlib import Path
import runpy
import shutil
import subprocess
import sys
import tempfile
import time

ROOT = Path(__file__).resolve().parents[2]
TESTER = ROOT / 'l2-test'
BUILD = ROOT / 'build'
DEFAULT = TESTER / 'main/CompactCHI/config/cchitest.ini'
STRESS = TESTER / 'main/CompactCHI/config/stress.ini'
PATTERNS = ('stream', 'same-set', 'mixed')
BOUNDARIES = ('deterministic-read', 'random-read', 'lower-snoop', 'victim', 'node-actions', 'configured')


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verification_digest():
    digest=hashlib.sha256()
    for p in (Path(__file__),ROOT/'src/test/test-verification-runner.py'):
        digest.update(str(p.relative_to(ROOT)).encode()+b'\0'+p.read_bytes())
    return digest.hexdigest()


def fingerprints(configs=(DEFAULT,STRESS)):
    units = runpy.run_path(str(ROOT/'src/test/run-units.py'))
    host = runpy.run_path(str(ROOT/'src/test/run-tester-foundation.py'))
    return dict(sourceDigest=units['source_digest'](), unitRunnerDigest=units['runner_digest'](),
                testerDigest=host['tester_digest'](), foundationGateDigest=host['gate_digest'](),
                verificationRunnerDigest=verification_digest(),
                configurationDigests={str(p):sha(p) for p in configs})


def execute(command, stream, timeout):
    process=subprocess.Popen(command,cwd=ROOT,stdout=stream,stderr=subprocess.STDOUT,start_new_session=True)
    try:
        return process.wait(timeout=timeout)
    except BaseException:
        if os.name=='posix':
            try:os.killpg(process.pid,signal.SIGTERM)
            except ProcessLookupError:pass
        else:process.terminate()
        try:process.wait(timeout=5)
        except subprocess.TimeoutExpired:
            if os.name=='posix':
                try:os.killpg(process.pid,signal.SIGKILL)
                except ProcessLookupError:pass
            else:process.kill()
            process.wait()
        raise


def qualified(results, required, unchanged):
    names = [r['name'] for r in results]
    return (len(names) == len(set(names)) and set(names) == set(required) and
            all(r.get('exitCode') == 0 and r.get('state') == 'passed' for r in results) and
            bool(unchanged) and all(unchanged.values()))


def pressure_coverage(evidence):
    assert set(evidence) == set(PATTERNS), 'required pressure mode missing'
    all_rows = [r for rows in evidence.values() for r in rows]
    assert all_rows and all(evidence.values()), 'pressure mode was skipped'
    assert max(r['resourceMaxima']['mshrs'] for r in evidence['stream']) >= 60, 'four-Slice REQ MSHR boundary absent'
    assert max(r['resourceMaxima']['responses'] for r in evidence['stream']) >= 16, 'CompAck context pressure absent'
    assert max(r['resourceMaxima']['writebacks'] for r in evidence['mixed']) >= 8, 'Compact receive pool pressure absent'
    assert all(max(r['perNodePeakOutstanding'].values()) >= 2 for r in all_rows)
    assert all(r.get('mutationRejections',0) >= 4 for r in all_rows), 'pressure checker negative checks missing'


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--seeds', nargs='+', type=int, default=[42,7,12345,17,9999])
    parser.add_argument('--stress-cycles', type=int, default=20000, help='injection duration per stress mode; drain follows')
    parser.add_argument('--timeout-seconds', type=int, default=3600, help='wall-time limit per gate, configurable for long soak runs')
    parser.add_argument('--stress-config', type=Path, default=STRESS, help='runtime node/memory/window INI fixture')
    parser.add_argument('--output', type=Path, help='new evidence directory (must not exist)')
    args = parser.parse_args(argv)
    if len(set(args.seeds)) != len(args.seeds) or any(s <= 0 or s > 0xffffffff for s in args.seeds):
        parser.error('seeds must be distinct nonzero 32-bit integers')
    if args.stress_cycles < 3000 or args.stress_cycles > 1000000000:
        parser.error('stress-cycles must be in 3000..1000000000')
    if args.timeout_seconds <= 0: parser.error('timeout-seconds must be positive')
    BUILD.mkdir(exist_ok=True)
    if args.output:
        out=args.output.resolve(); out.mkdir(parents=True,exist_ok=False)
    else: out=Path(tempfile.mkdtemp(prefix='verification-',dir=BUILD))
    units = runpy.run_path(str(ROOT/'src/test/run-units.py'))
    stress_config=args.stress_config.resolve()
    before=fingerprints((DEFAULT,stress_config))
    state=dict(state='running', result=None, scope='supported AnserL2 profile verification; not global architectural acceptance',
               parentHead=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip(),
               testerHead=subprocess.check_output(['git','rev-parse','HEAD'],cwd=TESTER,text=True).strip(),
               globalAcceptance=False, seeds=args.seeds, stressCycles=args.stress_cycles, timeoutSeconds=args.timeout_seconds,
               results=[], pressureEvidence={}, **before)
    required=['runner-contract','foundation','unit-focused','unit','verilog','native-build']
    for name in BOUNDARIES:
        for seed in args.seeds:
            required += [f'{name}-{seed}-native',f'{name}-{seed}-checker']
            if name=='victim': required += [f'{name}-{seed}-mutations']
    for name in PATTERNS:
        for seed in args.seeds: required += [f'stress-{name}-{seed}-native',f'stress-{name}-{seed}-checker']
    first_seed=args.seeds[0]
    required += [f'address-high-{first_seed}-native',f'address-high-{first_seed}-checker']
    state['requiredGates']=required
    record=out/'verification-acceptance.json'
    def save(): record.write_text(json.dumps(state,indent=2)+'\n')
    def run(name,command):
        log=out/(name+'.log'); state['active']=dict(name=name,command=command,log=str(log));save()
        print('RUN '+name,flush=True); start=time.monotonic()
        with log.open('w') as stream:
            code=execute(command,stream,args.timeout_seconds)
        row=dict(name=name,state='passed' if code==0 else 'failed',exitCode=code,
                 command=command,log=str(log),logDigest=sha(log),elapsedSeconds=round(time.monotonic()-start,3))
        state['results'].append(row);save()
        if code: raise RuntimeError(name+' failed: '+str(log))
        return row
    save()
    try:
        run('runner-contract',[sys.executable,str(ROOT/'src/test/test-verification-runner.py')])
        run('foundation',['make','tester-foundation'])
        for label in ('unit-focused','unit'):
            path=BUILD/(label+'-acceptance.json')
            accepted=json.loads(path.read_text()) if path.exists() else {}
            fresh=(accepted.get('state')=='passed' and accepted.get('sourceDigest')==before['sourceDigest'] and
                   accepted.get('runnerDigest')==before['unitRunnerDigest'] and
                   accepted.get('sourceUnchanged') and accepted.get('runnerUnchanged') and accepted.get('testCount',0)>0 and
                   accepted.get('exitCode') == 0 and accepted.get('suites') ==
                   units['selectors'](units['unit_suites']())['focused' if label=='unit-focused' else 'full'])
            if not fresh: run(label,['make',label])
            else: state['results'].append(dict(name=label,state='passed',exitCode=0,reusedMatchingFingerprint=True))
            shutil.copy2(path,out/path.name)
            accepted=json.loads(path.read_text())
            assert accepted['state']=='passed' and accepted['sourceDigest']==before['sourceDigest']
            assert accepted['runnerDigest']==before['unitRunnerDigest'] and accepted['sourceUnchanged'] and accepted['runnerUnchanged']
            assert accepted['exitCode']==0 and accepted['testCount']>0
            state.setdefault('moduleEvidence',{})[label]=dict(path=str(out/path.name),sha256=sha(out/path.name),tests=accepted['testCount'])
            save()
        with (BUILD/'verification.lock').open('a') as lock:
            fcntl.flock(lock,fcntl.LOCK_EX)
            run('verilog',['make','verilog-debug'])
            sv=BUILD/'L2Cache.sv'; state['svDigest']=sha(sv)
            obj=BUILD/'compactchi-verification-obj'; binary=obj/'VL2Cache'
            run('native-build',['make','-C',str(TESTER),'compactchi-build','THREADS_BUILD=4',
                                'DUT_SV='+str(sv),'COMPACTCHI_OBJ_DIR='+str(obj)])
            state['binaryDigest']=sha(binary)
            cases=[(p,p,DEFAULT,False) for p in BOUNDARIES]
            for pattern in PATTERNS:
                ini=configparser.ConfigParser();ini.read(stress_config)
                ini['tltest.stress']['pattern']=pattern
                ini['tltest.stress']['cycles']=str(args.stress_cycles)
                ini['tltest.config']['maximum_cycle']=str(args.stress_cycles+60000)
                path=out/('stress-'+pattern+'.ini')
                with path.open('w') as stream:ini.write(stream)
                cases.append(('stress-'+pattern,'stress',path,True))
                state['pressureEvidence'][pattern]=[]
            high=configparser.ConfigParser();high.read(stress_config)
            high['tltest.stress']['pattern']='stream';high['tltest.stress']['cycles']='3000'
            slots=int(high['tltest.config']['core'])*(int(high['tltest.config']['core.tl_c'])+int(high['tltest.config']['core.tl_ul'])+1)*int(high['tltest.stress']['lanes'])
            high['tltest.config']['memory.start']=str((1<<48)-slots*64)
            high['tltest.config']['memory.end']=str(1<<48)
            high['tltest.config']['mmio.start']=str(0x200000);high['tltest.config']['mmio.end']=str(0x210000)
            high['tltest.config']['maximum_cycle']='63000'
            high_path=out/'address-high.ini'
            with high_path.open('w') as stream:high.write(stream)
            cases.append(('address-high','stress',high_path,False))
            for name,profile,config,pressure in cases:
                for seed in ([first_seed] if name=='address-high' else args.seeds):
                    name_seed=f'{name}-{seed}'; dest=out/name_seed
                    config_digest=sha(config)
                    row=run(name_seed+'-native',[str(binary),str(seed),str(dest),profile,'-','-',str(config)])
                    native=json.loads((dest/str(seed)/'native-result.json').read_text())
                    assert native['state']=='finished' and native['stimulusComplete'] and not native['timeout'] and native['seed']==seed
                    run(name_seed+'-checker',[sys.executable,str(TESTER/'main/CompactCHI/check-dut-trace.py'),str(dest/str(seed)),profile])
                    if profile=='victim':run(name_seed+'-mutations',[sys.executable,str(TESTER/'main/CompactCHI/check-victim-events.py'),str(dest/str(seed))])
                    evidence=dest/str(seed)/'trace-evidence.json'
                    assert sha(config)==config_digest and sha(dest/str(seed)/'cchitest.ini')==config_digest
                    row.update(configurationDigest=config_digest,traceEvidence=str(evidence),traceEvidenceDigest=sha(evidence))
                    if pressure:state['pressureEvidence'][name.removeprefix('stress-')].append(json.loads(evidence.read_text())['nodeEvidence']['stress'])
                    save()
            pressure_coverage(state['pressureEvidence'])
            after=fingerprints((DEFAULT,stress_config))
            state['fingerprintsUnchanged']={k:v==after[k] for k,v in before.items()}
            state['fingerprintsUnchanged']['sv']=sha(sv)==state['svDigest']
            state['fingerprintsUnchanged']['binary']=sha(binary)==state['binaryDigest']
            assert qualified(state['results'],required,state['fingerprintsUnchanged']), 'incomplete/failed/stale verification gates'
        state.update(state='passed',result='PASS')
    except (Exception,KeyboardInterrupt) as error:
        state.update(state='failed',result='FAIL',errorType=type(error).__name__,error=str(error) or type(error).__name__,failedGate=state.get('active'))
        print(state['error'],file=sys.stderr)
    state.pop('active',None);save()
    print('Evidence: '+str(record),flush=True)
    print(state['result'],flush=True)
    return 0 if state['state']=='passed' else 1


if __name__=='__main__':
    raise SystemExit(main())

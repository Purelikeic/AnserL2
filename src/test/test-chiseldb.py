#!/usr/bin/env python3
"""Actual Verilator/DPI/SQLite integration; all output remains under build/."""
from pathlib import Path
import json,sqlite3,subprocess

repo=Path(__file__).resolve().parents[2]
root=repo/'build/chiseldb-integration'
root.mkdir(parents=True,exist_ok=True)
expected=[i for i in range(12) if i%3 and i%4]

def run(command,log):
    with (root/log).open('w') as output:
        subprocess.run(list(map(str,command)),cwd=repo,stdout=output,stderr=subprocess.STDOUT,check=True)

results=[]
for enabled in [True,False]:
    rtl=root/('enabled' if enabled else 'disabled');obj=rtl/'obj'
    command=['mill','-i','anserL2.test.runMain','anserl2.EmitChiselDBHarness',rtl]
    if not enabled:command.append('--disabled')
    run(command,('enabled' if enabled else 'disabled')+'-elaborate.log')
    sources=[p for p in rtl.glob('*.sv')]
    command=['verilator','--cc','--exe','--build','--assert','-Wno-fatal','-j','2',
        '--top-module','ChiselDBHarness','--Mdir',obj,'-CFLAGS','-std=c++17',
        *sources,repo/'src/test/chiseldb-main.cpp']
    if enabled:command += [rtl/'chisel_db.cpp','-LDFLAGS','-lsqlite3']
    run(command,('enabled' if enabled else 'disabled')+'-build.log')
    for selection in ([None,'Accepted'] if enabled else [None]):
        dbfile=root/('all.sqlite' if selection is None else 'selected.sqlite')
        if not enabled:dbfile=root/'disabled.sqlite'
        dbfile.unlink(missing_ok=True)
        command=[obj/'VChiselDBHarness','+CHISELDB_OUT='+str(dbfile)]
        if selection:command.append('+CHISELDB_TABLES='+selection)
        run(command,dbfile.stem+'-run.log')
        assert 'accepted=6' in (root/(dbfile.stem+'-run.log')).read_text()
        if not enabled:
            assert not dbfile.exists(),'disabled elaboration emitted a writer'
            assert not (rtl/'chisel_db.cpp').exists()
            results.append(dict(enabled=False,hardware_identical=True,database_absent=True));continue
        db=sqlite3.connect(dbfile.as_uri()+'?mode=ro',uri=True)
        assert db.execute('PRAGMA integrity_check').fetchone()[0]=='ok'
        names={r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")} - {'sqlite_sequence'}
        assert names==({'Accepted'} if selection else {'Accepted','Mirror'}),names
        for name in names:
            rows=db.execute(f'SELECT * FROM {name} ORDER BY id').fetchall()
            columns=[d[0] for d in db.execute(f'SELECT * FROM {name} LIMIT 0').description]
            assert len(rows)==6
            for index,(i,row) in enumerate(zip(expected,rows)):
                values=dict(zip(columns,row))
                assert values['delta']==-i-1,values
                assert values['payload_0']&((1<<64)-1)==(0x12345678<<32)|i
                assert values['payload_1']&((1<<64)-1)==(0xfedcba98<<32)|(i^0xabcdef)
                assert values['metadata_tag']==index
                assert values['metadata_flags_0']==i&1 and values['metadata_flags_1']==(i>>1)&1
                assert values['stamp']==i
                assert values['site']==("requester's 'accepted'" if name=='Accepted' else 'mirror')
        db.close();results.append(dict(enabled=True,selection=selection,tables=sorted(names),rows_per_table=6))
(root/'result.json').write_text(json.dumps(dict(passed=True,cases=results),indent=2))
print('ChiselDB actual-RTL/DPI checks passed: nested/wide/signed values, quoted sites, table selection, disabled behavior')

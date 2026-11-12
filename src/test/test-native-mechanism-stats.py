#!/usr/bin/env python3
"""Synthetic tests for read-only join/window arithmetic, not DUT expectations."""
import runpy
from pathlib import Path
import sqlite3
from tempfile import TemporaryDirectory

here = Path(__file__).resolve().parent
tools = runpy.run_path(str(here / "native-mechanism-stats.py"))
profile = dict(slices=4, mshrsPerSlice=16, wbbReservedPerSlice=8, mshrBits=4, mmioEntries=16)
with TemporaryDirectory() as directory:
    db = Path(directory) / "events.sqlite"
    with sqlite3.connect(db) as conn:
        conn.executescript('''
CREATE TABLE CchiReq(id INTEGER,stamp INTEGER,message_srcID INTEGER,message_txnID INTEGER,
 message_opcode INTEGER,message_size INTEGER,message_expCompData INTEGER,message_addr INTEGER,
 message_traceTag INTEGER,accepted INTEGER);
CREATE TABLE CchiTxDat(id INTEGER,stamp INTEGER,message_tgtID INTEGER,message_txnID INTEGER,
 message_opcode INTEGER,message_dataID INTEGER,message_respErr INTEGER,accepted INTEGER);
CREATE TABLE L2Resources(stamp INTEGER,ready INTEGER,mshrs INTEGER,writebacks INTEGER,credits INTEGER);
CREATE TABLE HomeReq(stamp INTEGER,message_opcode INTEGER,accepted INTEGER,message_allowRetry INTEGER);
CREATE TABLE L2Prefetch(train_valid INTEGER,issue_valid INTEGER,drop_valid INTEGER,complete_valid INTEGER);
''')
        conn.executemany("INSERT INTO CchiReq VALUES(?,?,?,?,?,?,?,?,?,?)", [
            (1,1,2,7,3,6,1,4096,0,1), (2,20,2,7,3,6,1,4160,0,1),
            (3,30,3,7,3,6,1,4224,0,1), (4,19,2,7,3,6,1,4160,0,0)])
        conn.executemany("INSERT INTO CchiTxDat VALUES(?,?,?,?,?,?,?,?)", [
            (1,10,2,7,0,1,0,1), (2,11,2,7,0,0,0,1),
            (3,25,2,7,0,0,0,1), (4,26,2,7,0,1,0,1),
            (5,35,3,7,0,1,0,1), (6,36,3,7,0,0,0,1),
            (7,24,2,7,0,0,0,0)])
        conn.executemany("INSERT INTO L2Resources VALUES(?,?,?,?,?)",
                         [(stamp, int(stamp >= 10), int(stamp < 36), 0, 0) for stamp in range(41)])
        conn.executemany("INSERT INTO HomeReq VALUES(?,?,?,?)", [(2,38,1,1),(21,38,1,0),(31,38,1,1)])
        conn.execute("INSERT INTO L2Prefetch VALUES(0,0,0,0)")
    result = tools["analyze"](db, profile)
    assert result["raw"]["samples"] == 3 and result["raw"]["max"] == 10
    assert result["initializationFiltered"]["samples"] == 2
    assert result["initializationFiltered"]["histogram"] == {6:2}
    assert result["excludedBeforeReady"] == 1
    assert result["resourceWindow"] == dict(start=10,end=36,samples=27,
        meaning="ready to final demand completion; excludes terminal storage scans, not PBOP learning")
    assert result["downstream"]["allAcceptedRequests"] == 3
    assert result["downstream"]["retryReissues"] == 1
    assert result["resources"]["writebacks"]["max"] == 0
    # Neither repeated TxnID generation nor another requester's same TxnID may
    # donate a beat. A duplicate or missing accepted beat must fail, not average.
    with sqlite3.connect(db) as conn:
        conn.execute("UPDATE CchiTxDat SET message_dataID=0 WHERE id=4")
    try: tools["analyze"](db, profile)
    except AssertionError: pass
    else: raise AssertionError("duplicate beat was accepted")
    with sqlite3.connect(db) as conn:
        conn.execute("UPDATE CchiTxDat SET message_dataID=1 WHERE id=4")
        conn.execute("DELETE FROM CchiTxDat WHERE id=6")
    try: tools["analyze"](db, profile)
    except AssertionError: pass
    else: raise AssertionError("incomplete data was accepted")
print("Native statistics: TxnID generations/requesters, accepted-only beats, reset/window exclusion, resource denominator and malformed-data negatives passed")

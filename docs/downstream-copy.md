# Downstream controller copy manifest

Status: **Step 1 (CMO mapping + TXREQ copy) implemented; CMO 3/3 and TXREQ/Slice 8/8 targeted tests pass. Post-commit full-unit failure-set verification is pending. No merge/push is authorized.**

## Scope and baseline

- Task worktree: `/Users/pure/Projects/work/AnserL2-downstream-copy`, branch `downstream-copy`, based on clean `main@881e3ef`.
- Source worktree `/Users/pure/Projects/work/AnserL2` remains on main and is not modified by this task. No push.
- Reference: CoupledL2 `kunminghu-v2@101b7955c256286de81b8dfeaf0a67f14574422d`, `src/main/scala/coupledL2/tl2chi/`.
- Frozen: MSHRCtl, MainPipe, MSHR, Directory/storage, upstream Compact CHI, ECC/DFT/MBIST. L2Slice is frozen except the operator-authorized downstream RSP queue/admission/block/observation wiring.
- Recorded historical baseline: **47 suites / 304 tests, 304 passed**, 45 min 8 s, at `8f741d1a41aabb853ca70a5e40395a17bc869448`. Only README changed between that tested commit and task base `881e3ef`.
- Historical evidence: `/Users/pure/Projects/work/temp/make-unit-8f741d1.log`, `.head`, `.exit` (`0`). This is not a newly executed full regression.
- Task evidence directory: `/Users/pure/Projects/work/temp/downstream-copy/`. Exact reference files, hashes, source diffs and logs are preserved; no artifacts deleted.
- Manual: `/Users/pure/Projects/work/docs/guide/amba-chi-architecture-specification.pdf`, **ARM IHI 0050E.b (ID081621)**. Fresh text: `/Users/pure/Projects/work/temp/downstream-copy-IHI0050Eb.txt`. Existing `temp/chi-spec.txt` identifies Issue G and is not normative evidence here.

## Effective valid contract

The operator selected option 1 after preparation commit `2120c8b` and narrowed rule 4:

- Physical CHI, L-Credit and legacy interfaces retain their external valid/transfer contract.
- Internal TaskBundle offers may be withdrawn when reference stall rises, provided the ingress queue retains the flit and the consumer does not depend on persistent valid.
- RXSNP returns to the reference queue and handshake equations; no output held/skid state is added.
- WBB/CMO blocking and nested-owner reservation are **adapter-only** extensions authorized by the operator. WBB blocking must not suppress nestedPending.
- A stateful exception is considered only if the real consumer test fails. It has not failed after this change; option 2 is not used.

The earlier pause is resolved by this corrected interface requirement. Reference task valid withdrawal is not an E.b defect. The original pre-fix evidence remains in git history and `rxsnp-baseline.log`.

## Controllers

Reference paths below are relative to `src/main/scala/coupledL2/tl2chi/`; current paths are relative to `src/main/scala/anserl2/`.

| controller | reference file | current file | adapter | tests | status |
| --- | --- | --- | --- | --- | --- |
| RXSNP | `RXSNP.scala` | `chi/RXSNP.scala` | Copied RXSNPCore plus public RXSNP adapter; extraBlock and head observation ports; TaskBundle/MSHRInfo/address/state mapping | DownstreamCopyRXSNPSpec: **9/9**; **5 related suites / 127 tests pass** | PASS; one-controller commit |
| TXREQ | `TXREQ.scala` | `chi/TXREQ.scala` | TaskBundle → CHIREQ before reference FIFO; status/ID/address/SAM mapping; active MSHRCtl CMO mapping uses chi.Opcode | CMO **3/3**; TXREQ + Slice **8/8** pass | Implemented; post-commit full unit pending |
| TXDAT | `TXDAT.scala` | `chi/TXDAT.scala` | Task/data types, widths and IDs; retain reference task FIFO and two beat FIFOs | Existing downstream suites; new directed tests pending | Snapshot/diff saved; replacement not started |
| TXRSP | `TXRSP.scala` | `chi/TXRSP.scala` | Unified reference FIFO and reservation equations; local type/ID/status mapping plus authorized L2Slice aggregate RSP reservations | **7 targeted tests pass**; original **47 suites / 304 cases pass**; independent **2 suites / 23 integration tests pass**; elaboration passes | RSP acceptance PASS; seven other planned boundary fixes remain |
| LinkLayer | `chi/LinkLayer.scala` | `chi/LinkLayer.scala` | Local parameters/message types; preserve FSM, L-Credit, syscoreq/syscoack | Existing LinkLayerSpec; new legacy/sysco/MMIO physical-boundary regressions reproduce failures | Snapshot/diff saved; replacement not started |
| RXRSP | `RXRSP.scala` | Existing L2Slice/L2Cache receive path | No need for copy established | Directed reception coverage pending | Snapshot only; preserve current path unless required |
| RXDAT | `RXDAT.scala` | Existing L2Slice/L2Cache/MMIOBridge receive path | 64B MMIO needs storage for both physical response beats | New physical back-to-back MMIO test prepared | Snapshot only; preserve current path unless required |

`source-hashes.json` records initial SHA-256 for the five mandatory controllers. `*-baseline.diff` contains reference-to-initial-source comparisons. `RXSNP-reference-adapter.diff` contains the actual copied/adapted RXSNP comparison.

## RXSNP copy and adapter audit

The core retains reference comments, conflict/nesting masks, depth-2 non-flow queue, combinational task handshake, stall counter and assertions. The only added core control term is the explicitly authorized `|| io.extraBlock`. There is no held task, extra FIFO, changed arbitration priority or replacement FSM.

| reference item | AnserL2 mapping |
| --- | --- |
| Parameters / TL2CHIL2Module | Explicit ChiParams/CacheParams and Module; original class becomes RXSNPCore |
| reqTag | MSHRInfo.tag |
| w_grantfirst, w_rprobeacklast, w_releaseack | wGrantFirst, wRprobeAckLast, wReleaseAck |
| s_release, s_cmoresp, s_cmometaw | sRelease, sCmoResp, sCmoMetaW |
| w_replResp, releaseToClean | wReplResp, victimToClean |
| isValid / INVALID | CacheState.I comparison |
| parseAddress | CacheAddress.tag/set and line offset extraction |
| optional TaskBundle fields | Corresponding local fields, preserving values |
| MetaEntry / MergeTaskBundle task storage | MetaSnapshot / MergeTaskSnapshot with bit-preserving metadata conversion |
| utility.ParallelOR | Local bitwise-OR helper; no third-party utility dependency |
| snpHitRelease fields | Preserved; adapter also maps to snpHitVictim aliases and owner way |
| task opcode / destinations | InternalOpcode.Snoop; ChiRsp/ChiDat, plus Dct for forwarding snoops, using chi/Opcode.scala helpers |

Adapter-only added core ports:

| port | direction | purpose |
| --- | --- | --- |
| extraBlock | Input Bool | WBB same set/tag conflict OR existing CMO victim-reservation guard |
| headValid | Output Bool | Observe the queued head even when task.valid is withdrawn |
| queued | Output UInt(2) | Preserve the existing public resource observation |

The public RXSNP ports and their L2Slice connections are unchanged. Its adapter computes:

```scala
core.io.extraBlock := wbfBlock || cmoVictimBlocked
io.nestedPending.valid := core.io.headValid && task.snpHitRelease && !cmoVictimBlocked
io.nestedPending.bits := task.snpHitReleaseIdx
```

`task.snpHitRelease` and its index come from the reference replaceNestSnpMask. **wbfBlock is absent from nestedPending.** The CMO guard retains its existing independent owner-reservation meaning, including the willFree window. Supported-opcode assertions remain at the adapter boundary, now using only `chi/Opcode.scala` constants.

Non-interface differences from the raw reference are limited to the operator-authorized adapter extensions, preserved AnserL2 supported-profile assertion, provenance/SPEC comments and trailing-whitespace cleanup. Reference control equations are not otherwise rewritten. The removed held/heldTask behavior belonged to the old AnserL2 adaptation.

## SPEC clauses

- **SPEC: IHI0050E.b §2.2.2:** SNP request fields and address representation.
- **SPEC: IHI0050E.b §13.10.17, Table 13-15:** SNP opcodes; directed tests use SnpShared = 0x01. The adapter obtains constants/helpers from chi/Opcode.scala.
- **SPEC: IHI0050E.b §13.10.17, Table 13-14:** SnpResp = 0x01, checked after real RequestArb/MainPipe consumption.
- **SPEC: IHI0050E.b §13.10.17, Table 13-12:** CleanShared = 0x08, CleanInvalid = 0x09, MakeInvalid = 0x0a. Step 1 corrects the active MSHRCtl mapping and compatibility aliases to use chi/Opcode.scala.
- **SPEC: IHI0050E.b §13.10.1–§13.10.3:** TgtID/SrcID/HomeNID meanings. The authorized direct-MSHR port mapping supplies the local SrcID before the Slice observation boundary; the saved HomeNID/DBID response context remains unchanged.
- **SPEC: IHI0050E.b §14.2.1:** each physical flit consumes an issued L-Credit; receivers guarantee acceptance for issued credits; credits cannot be used in their arrival cycle.
- **SPEC: IHI0050E.b §15.2 and §15.2.1:** four-phase sysco handshake, admission after SYSCOACK, and transaction/data drain before SYSCOREQ deassertion.
- E.b does not specify the internal Chisel TaskBundle handshake. Revocable task offers, extraBlock and nestedPending are reference/adapter contracts, not invented E.b clauses. Historical TileLink comments retained in the reference core describe the reference design, not the upstream protocol of AnserL2.

## RXSNP directed validation

Command: `mill anserL2.test.testOnly anserl2.DownstreamCopyRXSNPSpec`.

The suite is derived from the reference queue/handshake and the operator's adapter contract. It connects actual production RXSNP, with actual unchanged RequestArb/MainPipe for the consumer scenario.

| coverage | pre-fix | copied core + adapter |
| --- | --- | --- |
| Conflict withdraws task offer while queued flit remains | FAIL: held keeps valid high | PASS |
| One input produces exactly one task handshake | FAIL: 2 deliveries | PASS: 1 delivery |
| WBB blocks Snoop until conflict clears | PASS | PASS |
| Nested owner remains reserved while WBB blocks delivery | FAIL: nestedPending suppressed | PASS: owner 1 retained |
| Clean-release nested metadata and aliases | PASS | PASS |
| CMO victim guard included in extraBlock | FAIL | PASS |
| Two consecutive inputs retained and drained in FIFO order | PASS | PASS |
| Real RequestArb/MainPipe ignore withdrawn offer and respond once | FAIL before copy | PASS: 1 acceptance / 1 SnpResp |
| Minimal reference handshake characterization | PASS | PASS |

Pre-fix: **1 suite / 9 tests, 4 passed / 5 failed**, `rxsnp-adapter-red.log`.
Post-fix: **1 suite / 9 tests, 9 passed**, `rxsnp-adapter-green.log`.
The earlier stability test was updated to the operator's corrected internal interface requirement; no test is ignored or deleted. No production consumer code was changed to make the test pass.

Related command: `mill anserL2.test.testOnly anserl2.RequestArbSpec anserl2.MainPipeSpec anserl2.DownstreamSliceSpec anserl2.ReplacementIntegrationSpec anserl2.MSHRCtlSpec`.
Related result: **5 suites / 127 tests, 127 passed, no failures or aborted suites**, 13 min 38 s. Evidence: `rxsnp-related.log`, `rxsnp-related-result.json`. Together with the directed suite: **6 suites / 136 tests passed**; this is a targeted regression, not a full-unit count.

## Other known-issue regressions

`DownstreamCopyBoundarySpec` and `DownstreamCopyTXRSPSpec` were run on production RTL at RXSNP commit `14aa7cf`, before changing any other production path. The final physical Home model acknowledges link activation after request, performs sysco connection in four phases, keeps FLITPEND high ahead of data, and checks at least two RXDAT credits were advertised before sending both MMIO flits.

Command: `mill anserL2.test.testOnly anserl2.DownstreamCopyBoundarySpec anserl2.DownstreamCopyTXRSPSpec`.

| known issue | directed pre-fix result |
| --- | --- |
| CMO opcode | 3 failures: observed 0x10 / 0x11 / 0x0f versus E.b 0x08 / 0x09 / 0x0a |
| TXRSP simultaneous sources | FAIL: TxnIDs 11 and 22 delivered despite only pipe 11 handshaking |
| TXRSP pending output | FAIL: a new pipe offer withdraws the existing MSHR output valid |
| TX legacy ready | FAIL: queued MMIO request disappears without a physical credit |
| sysco admission | FAIL: cache-enabling request is sent before SYSCOACK |
| sysco exit | FAIL: SYSCOREQ falls while flushDone is still low |
| MMIO 64B RXDAT | FAIL: two credited physical data flits yield only the first upstream beat |

Final pre-fix count: **2 suites / 9 tests, 9 expected failures, no aborted suites**. Logs/metadata: `boundaries-red-final.log`, `boundaries-red-final-result.json`. Earlier draft Home-model output remains in `boundaries-red.log` but is superseded by this final run. Together with the RXSNP failure tests, all six original known-issue categories now have observed pre-fix failures. No expected result is derived from the old controller behavior.

## TXRSP copy and authorized Slice reservation wiring

The operator resolved the TXRSP boundary stop by authorizing **only L2Slice's downstream RSP queue, admission, capacity and block wiring**. MainPipe, MSHRCtl, Directory, upstream Compact CHI, other Slice paths and TXRSP's internal equations remain unchanged. No adapter FSM, extra queue, register cut or enlarged taskQueueDepth is introduced.

The controller source is exactly the previously reviewed `candidate`, copied from CoupledL2@101b795. Reference FIFO, source priority, valid/ready equations, full-2/full thresholds and assertions are retained. Type/port mappings: TaskBundle and PipeStatusWithCCHI; fromB to local non-MSHR Snoop; toTXRSP to txTarget; SrcID/TgtID local context; queued/block observation ports. Reference capacity maps to the existing AnserL2 max(4, mshrCount) transmit capacity, including its existing minimum of four for two reserved slots. Queue depth is not increased by this fix.

The initial candidate passed 2/2 source tests but failed the existing Slice saturation test with `in-flight overflow at TXRSP`. Those historical artifacts remain: TXRSP-candidate.scala, TXRSP-reference-candidate.diff, txrsp-candidate-worktree.diff, txrsp-directed-candidate.log and txrsp-slice-candidate.log/result.json. This was an unused-reservation-output wiring defect at the caller boundary; no reference assertion was removed to resolve it.

### Capacity and source ownership

The Slice now calculates the shared RSP reservation count as:

~~~text
R = chiRspQueue.count + downTxRsp.queued
  + reserved replay + s2 + s3 + pending s4 + pending s5 RSP tasks
Snoop block = reference blockSnpReqEntrance OR R >= taskQueueDepth
MSHR block  = reference blockMSHRReqEntrance OR R >= taskQueueDepth - 2
~~~

- Both physical queues remain at their existing sizes. The pre-queue stages reservations within the reference controller's budget; its storage does not create a second set of taskQueueDepth credits. Thus a four-entry reference budget saturates at four queued/reserved responses, plus the two independently buffered RXSNP input flits. Filling both physical arrays to four entries each would violate that unchanged reference reservation contract and is not used as the test's target capacity.
- Removed dontTouch(downTxRspBlock); its full/full-2 outputs now feed RequestArb's Snoop and MSHR replay block inputs, ORed with the aggregate count.
- A MainPipe-to-pre-queue enqueue and a pre-queue-to-TXRSP dequeue transfer an existing reservation. The pipeRsp bulk connection and MainPipe's handshake are unchanged. Assertions verify the total budget and the destination FIFO's reserved slot.
- Direct mshrRsp admission uses the same aggregate full-2 condition on both valid and ready connections. External MSHRCtl valid and saved response context are not modified; ready stays low until the transfer can allocate a reservation. The saved CompAck remains in the unchanged MSHRCtl queue while blocked. SrcID is mapped to io.l2NodeId at this port: the reference physical LinkMonitor normally supplies it, while AnserL2 also exposes the local Slice pre-link observation boundary.
- No ready signal contributes to a source valid expression. Admission depends only on FIFO counts and already-admitted stage status; the current combinational s1 winner is excluded. No combinational cycle or extra state was needed.
- Slice resource observation now includes downTxRsp.queued, so the copied controller's stored responses remain visible in the queue count.

**SPEC: IHI0050E.b §13.10.17**, Tables 13-14/15/16, supplies response, snoop and data encodings used by the tests. **SPEC: IHI0050E.b §14.2.1** constrains physical credited acceptance. The internal reservation arithmetic and shared pre-queue budget come from the reference caller contract and the authorized Slice wiring boundary, not an invented E.b internal-interface clause.

### Failure and passing evidence

- New saturation/recovery test failed before the copy/wiring fix: old bypass implementation accepted seven inputs rather than the reference budget's four reservations plus two ingress entries. Log: txrsp-capacity-red.log.
- Previously observed reference-candidate saturation failure: in-flight overflow at TXRSP, logged in txrsp-slice-candidate.log.
- Initial copy/wiring directed command: mill anserL2.test.testOnly anserl2.DownstreamCopyTXRSPSpec anserl2.DownstreamSliceSpec.
- Initial result: **2 suites / 7 tests, 7 passed**, 1 min 14 s (76.34 s including build), no failed or aborted suites. Log/metadata: txrsp-wiring-targeted-v1.log and txrsp-wiring-targeted-v1-result.json. After adding the SrcID mapping/check, the mixed-source reproduction and all seven cases passed again in the corrected full-unit run.
- Existing Slice saturation test now passes with four shared RSP reservations and two RXSNP ingress slots. Its old expectation of a separate serializer slot was updated because the copied TXRSP has only the unified FIFO; no scenario was removed.
- New saturation test holds the next producer, drains with intermittent ready, resumes admission, and checks all twelve response IDs in order with no duplicates and an empty queue afterward.
- New mixed-source test fills the RSP budget with Snoop responses, then generates a direct MSHR CompAck from a real read completion. It checks six SnpResp IDs, exactly one CompAck carrying DBID 41, both upstream data beats and final owner retirement.
- Both source-collision/stable-output tests still pass. Existing SAM/Home CompAck routing and forwarded-Snoop DCT scenarios also pass.

### Full validation

The authorized RSP production source and tests remained frozen throughout the corrected gates. Exact tracked source SHA-256 values and the tested worktree patch are preserved in txrsp-gates-v2-source-hashes.json and txrsp-gates-v2-worktree.diff. The final RTL/test/build files match that snapshot, and TXRSP remains byte-identical to the reviewed reference-derived candidate.

The first full-unit attempt was deliberately interrupted after three original integration cases exposed SrcID=0 at the local direct-MSHR observation boundary (expected local node ID 1). This was corrected solely in the authorized L2Slice mshrRsp field mapping, and the mixed-source test now checks SrcID/TgtID too. Preserved partial evidence: txrsp-unit.log, txrsp-unit-result.json and txrsp-unit-v1-interruption.json. That interrupted attempt is not a completed regression result.

Before restarting the full gates, the corrected mixed-source case passed (txrsp-mixed-v2.log, 16.68 s) and the original HomeNID/DBID/forwarded-Snoop integration reproduction passed (txrsp-integration-repro-v2.log, 35.45 s). The full commands now use the v2 evidence paths:

| command | log / result metadata | status |
| --- | --- | --- |
| make unit | txrsp-unit-v2.log / txrsp-unit-v2-result.json | **50 suites / 324 tests: 317 passed, 7 known boundary failures; 0 aborted/ignored/skipped. Exit 2; 56 min 32 s** |
| make test-integration | txrsp-integration-v2.log / txrsp-integration-v2-result.json | **2 suites / 23 tests, 23 passed; exit 0; 891.14 s including build** |
| make verilog | txrsp-elaboration-v2.log / txrsp-elaboration-v2-result.json | **PASS; exit 0; 6.73 s; build/L2Cache.sv generated** |

JUnit XML and raw test-runner results are copied into the evidence directory before subsequent commands can replace them. Full-unit JUnit analysis in txrsp-gates-v2-summary.json confirms **all original 47 suites / 304 cases passed**. The remaining thirteen passing cases are the nine RXSNP tests, two TXRSP tests and two new Slice boundary tests. All seven failures belong to DownstreamCopyBoundarySpec (CMO ×3, legacy ×1, sysco ×2, physical MMIO ×1). The full make unit command executed every case; the baseline selection is only a JUnit reporting breakdown, not an execution filter. The branch's complete unit gate remains red until those seven planned boundary fixes are implemented.

## Step 1: CMO mapping and TXREQ copy

The operator accepted checkpoint fbc910f as intermediate and authorized the ordered remaining stages, with a full unit run after each commit and a strictly non-increasing failure set. The seven fbc910f failures remain the baseline for this comparison. No merge or push is permitted before final all-green acceptance and a separate merge confirmation.

- The active MSHRCtl first-request mapping now reads CleanShared/CleanInvalid/MakeInvalid directly from chi.Opcode. **SPEC: IHI0050E.b §13.10.17, Table 13-12: 0x08/0x09/0x0a.** Scheduling, state bits, retry capture/replay and other opcode mappings are unchanged.
- chi/Opcode.scala exposes its existing E.b definitions through a canonical Opcode facade. The three compatibility names in CompactChi.scala point to those same definitions so existing callers and expected encodings cannot retain 0x10/0x11/0x0f. No upstream Compact CHI opcode was changed. This additional alias correction is part of the authorized CMO boundary mapping, not TXREQ control behavior.
- TXREQ was copied from CoupledL2@101b795. The FIFO now stores CHIREQ, as in the reference, and the local TaskBundle is encoded before enqueue. Pipe priority, source valid/ready, fixed s1 reservation, s2 credit return, FIFO depth/flow and assertions retain the reference equations.
- Package/module parameters and status fields map to local types; toTXREQ maps to the ChiReq destination bit. The shared TXBlockBundle type is reused from chi/Bundle.scala.
- The input address omits the Slice selector; the copied output reconstruction reinserts Slice ID. SAM lookup uses the restored full address and the local homeNodeId fallback. Local l2NodeId supplies SrcID; the remaining REQ fields preserve the existing TaskBundle mapping. **SPEC: IHI0050E.b §13.9.1 and §13.10.1–§13.10.3** cover the REQ/ID fields.
- The copied reference assertions are retained. The old TaskBundle-FIFO adaptation's additional enqueue diagnostics are not present in the reference source; replacing that adaptation with the reference CHIREQ FIFO removes those diagnostics without changing source handshake equations or weakening any test.
- No L2Slice wiring, MainPipe, Directory, upstream logic or TXREQ control equation was changed in this stage. The only MSHRCtl edit is the explicitly authorized three-entry CMO constant mapping.

Evidence in the task artifact directory:

| check | result | log |
| --- | --- | --- |
| Active-path CMO opcodes (existing pre-fix failures) | **3 failures before → 3 passed** | step1-cmo-targeted.log |
| TXREQ mapping, pipe/MSHR handshake and pipeline-slot reservation | **3/3 pass** | step1-txreq-related.log |
| Related Slice routing, saturation/recovery, direct CompAck and DCT | **5/5 pass** | step1-txreq-related.log |
| Post-commit make unit | Pending; expected remaining set is legacy ×1, sysco ×2, MMIO ×1 | step1-unit.log / step1-unit-summary.json |

The new TXREQ tests are derived from reference queue/credit equations and E.b request fields. The existing CMO tests retain their literal E.b expected values; they were not rewritten to match the implementation. Source/test/build hashes and the JUnit failure-set comparison will be recorded with the full run. README/Plan remain intermediate until final all-green acceptance.

## Remaining work

- RXSNP completed in `14aa7cf`; its 9 directed and 127 related tests pass.
- Known-issue pre-fix tests were committed in `50fca65`; all six categories have observed failures. At fbc910f, seven CMO/legacy/sysco/MMIO cases remained red; Step 1 turns the three CMO targeted cases green and awaits full verification of the remaining four.
- **3/5 mandatory production controllers implemented.** RXSNP is committed in 14aa7cf and TXRSP in fbc910f. TXREQ + CMO are implemented in this stage and await the post-commit full-unit checkpoint. TXDAT and LinkLayer remain.
- CMO mapping is corrected in Step 1. Observation-only TX legacy ports, sysco admission/flushDone exit and MMIO RXDAT buffering remain unfixed.
- Accepted fbc910f checkpoint: original 47/304 all pass; total 50/324 has 317 pass and 7 known failures; independent integration 2/23 all pass; elaboration passes. Step 1's post-commit full-unit result is pending. Historical baseline and the interrupted SrcID attempt remain separately recorded.

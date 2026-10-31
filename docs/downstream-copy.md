---
rtlCommit: 47dcd9210b329bfcae01b12a4a58c735ee1bc18c
---

# Downstream controller copy manifest

Status: **Merged into main at `47dcd92` with no conflicts. Fresh main release gates pass: 54 suites / 337 tests, integration 23/23 and elaboration. Push remains pending separate confirmation.**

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
| TXREQ | `TXREQ.scala` | `chi/TXREQ.scala` | TaskBundle → CHIREQ before reference FIFO; status/ID/address/SAM mapping; active MSHRCtl CMO mapping uses chi.Opcode | CMO **3/3**; TXREQ/Slice **8/8**; full **51/327: 323 pass / 4 expected failures** | PASS; ba6d8ed |
| TXDAT | `TXDAT.scala` | `chi/TXDAT.scala` | Reference task + two beat FIFOs/serializer; data/ID/integrity mappings; queued observation; aggregate DAT/DCT reservations | **4 direct + 6 Slice tests pass; full 52/332: 328 pass / 4 expected failures** | PASS; 85369b0 |
| TXRSP | `TXRSP.scala` | `chi/TXRSP.scala` | Unified reference FIFO and reservation equations; local type/ID/status mapping plus authorized L2Slice aggregate RSP reservations | **7 targeted tests pass**; original **47 suites / 304 cases pass**; independent **2 suites / 23 integration tests pass**; elaboration passes | RSP acceptance PASS; seven other planned boundary fixes remain |
| LinkLayer | `chi/LinkLayer.scala` | `chi/LinkLayer.scala` | Copied credit/link/sysco equations; standalone types/ports; caller sysco policy and pure taps | **5/5 link/wire tests; 7/8 physical boundaries**, only expected MMIO failure; corrected compatibility repros pass | Implemented; post-commit full checkpoint next |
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
| Post-commit make unit | **51 suites / 327 tests: 323 pass / 4 expected failures**, 3295.17 s; CMO ×3 resolved; no new failures, missing previous cases, skipped cases or source-hash changes | step1-unit.log / step1-unit-summary.json |

The new TXREQ tests are derived from reference queue/credit equations and E.b request fields. The existing CMO tests retain their literal E.b expected values; they were not rewritten to match the implementation. Source/test/build hashes and the complete JUnit comparison are preserved in step1-unit-source-hashes.json and step1-unit-summary.json. The failure set decreased exactly from seven to four. README/Plan remain intermediate until final all-green acceptance.

## Step 2: TXDAT copy and DAT/DCT reservation wiring

- Copy source: CoupledL2 kunminghu-v2@101b795 TXDAT.scala. The task FIFO, **two separate beat FIFOs**, active-line serializer, lowest-pending-beat selection, full/full-2 equations, dequeue timing, valid/ready and reference assertions are retained. All existing FIFO depths map to max(4, mshrCount); no queue is enlarged.
- Type/field mappings: local CacheParams/ChiParams and TaskWithData; DSBlock Vec storage through bit-preserving asUInt/asTypeOf conversions; local TXDATBeat replaces the reference DSBeat; local SrcID and TaskBundle CHI fields; CCID/DataID widths; flat local DataCheck/Poison ports.
- The reference utility ParallelPriorityMux is replaced by a local lowest-set-bit Mux1H helper, selecting the same beat cleared by PriorityEncoderOH. The shared TXDATBlockBundle is reused from chi/Bundle.scala. Utility SECDED generation is outside the standalone profile; supported DataCheck is odd parity, with no ECC library added.
- **SPEC: IHI0050E.b §2.10.3:** disabled outbound WriteData/Snoop Data bytes must be zero; CopyBackWrData_I and WriteDataCancel have BE=0. The copied deassertData hardware masks the outbound payload and parity is calculated over that transmitted payload. Tests deliberately supply nonzero unused input bytes; no input-zero assumption is used.
- **SPEC: IHI0050E.b §13.10.49/50:** CCID and DataID identify 16-byte chunks. A 64B line on the 256-bit port produces DataID 0 and 2. The reference selector starts with the lowest pending beat, including when the request CCID is 2.
- Adapter-only added port: queued observes the reference task FIFO count. The serializer's active line remains separate storage exactly as in the reference; its dequeue returns a queue reservation.
- Authorized L2Slice wiring sums each port's pre-queue, copied FIFO and admitted pipeline tasks. Normal DAT uses Snoop/full and MSHR/full-2. The existing dedicated DCT policy is preserved: new Snoop entrance uses full-2; already-owned MSHR DCT replays use full capacity. Reference block outputs feed those same existing caller roles.
- Each TXDAT instance receives a status view qualified by its actual destination. The DCT destination bit maps to the copied core's ChiDat bit in the status view. This prevents unrelated normal/DCT traffic being counted in the other instance; it changes no task payload or owner.
- Queue sizes, MainPipe/MSHRCtl/Directory/upstream logic, DCT scheduling/ownership, output arbitration and controller state equations are unchanged. Slice queue observation now includes the stored normal/DCT task counts.

| test | pre-copy | post-copy/wiring | evidence |
| --- | --- | --- | --- |
| 64B serialization/CCID/DataID/stalled fields | FAIL: offset 32 selected DataID 2 first | PASS | step2-txdat-red.log / step2-txdat-green.log |
| Disabled outbound bytes with nonzero unused input | FAIL: BE=0 but data=0xdeadbeef | PASS: zero payload and matching parity | Same |
| DERR, Poison, DataCheck and FwdState | PASS | PASS | Same |
| Parallel task/beat queue alignment | PASS | PASS | Same |
| Cached Snoop data saturation/recovery | FAIL: in-flight overflow at TXDAT | PASS: 1 active line + 4 reserved task slots + 2 RXSNP ingress flits; 12 responses / 24 beats delivered once | step2-slice-red.log / step2-slice-related.log |
| Existing RSP routing/saturation/mixed CompAck and DCT replay cases | Prior checkpoint pass | **5/5 PASS**, DCT replay reservation unchanged | step2-slice-related.log |

Targeted results: **4/4 TXDAT tests + 6/6 Slice tests pass**. Post-commit full unit at 85369b0: **52 suites / 332 tests, 328 passed and the same four expected failures**, 3162.75 s. No new failures, missing previous cases, skipped cases or source-hash changes. Evidence: step2-unit.log, step2-unit-source-hashes.json and step2-unit-summary.json. README/Plan remain intermediate.

## Step 3: LinkLayer copy, physical-only boundary and sysco policy

- Copy source: CoupledL2@101b795 chi/LinkLayer.scala. Link activation, L-Credit pool/inflight accounting, credit-return handling, valid/ready, queueing, priorities and syscoreq/syscoack equations retain the reference implementation. Local ChiParams replace CDE Parameters; the existing local exitco port is the flat form of the optional reference port. LCrdyIn is a local type-only mapping from the reference AsyncBridge bundle; no async bridge logic is copied.
- Three utility-only performance hooks (XSPerfHistogram, XSPerfAccumulate, QueuePerf) are omitted because the standalone project has no utility dependency. Reference functional counters and dontTouchs remain. These instrumentation differences affect no handshake or controller state.
- **SPEC: IHI0050E.b §13.9.1, Table 13-6:** wire QoS begins at bit zero, followed by TgtID/SrcID/TxnID/ReturnNID/StashNIDValid/ReturnTxnID and other fields. The reference getElements ordering is retained. Native Chisel Bundle.asUInt is not this CHI wire format; test-only ChiTestWire explicitly packs/unpacks it. An independent fixed-bit-position REQ test verifies the format.
- A temporary wrong diagnosis replaced reference packing with native asUInt/asTypeOf. The independent bit-position test rejected it. Those production changes were withdrawn before commit; the reference serializer/decoder is restored. Diagnostic logs are retained; no debug printf remains in source.
- **SPEC: IHI0050E.b §13.11:** a link-return flit has Opcode=0 and TxnID=0, while unused fields may be nonzero. Two new tests cover both blocking modes and fail on the old all-bits-zero return detector. The copied detector identifies the opcode, as required by the reference.
- Production TX legacy ports are observation-only: all link.ready OR legacy.ready connections are removed. Old RX injection pins are retained inert (ready=false); physical CHI is the only active RX source. The controller's reference protocol/credit behavior is not bypassed.
- **SPEC: IHI0050E.b §15.2/15.2.1:** Slice cacheable TXREQ source valid/ready is qualified by SYSCOREQ && SYSCOACK. MMIO remains outside the cacheable gate.
- Caller exit intent waits for all Slice flushDone, outstanding TX outputs and existing MMIO to drain. One caller policy register holds the intent across the four-phase handshake and the copied monitor's registered output. No LinkMonitor FSM equation changes. A new MMIO offer can request reactivation while flush remains asserted, without losing an already accepted context.
- Canonical downstream compatibility opcode names now all delegate to chi/Opcode.scala; their values do not change in this stage. X_OPCODE keeps constant opcodes as width-correct literals, avoiding hardware bit-extraction nodes when aliases are inspected by test code; dynamic behavior is unchanged.

### Physical test migration

Legacy typed top-level tests now use L2CacheCreditHarness, a test-only Home endpoint. Three credit-backed receive queues accept real TX flits; three credit-controlled senders supply RX flits. Legacy ready controls the Home receive queue and never any production tap. RX application traffic travels through the physical link. The fixture preserves the old MMIO sender gap; the independent physical back-to-back MMIO regression has no such gap.

All existing test cases and functional checks remain. Interface-level adaptations are documented:

- ReadReceipt ordering checks upstream data suppression and exact post-receipt payload, rather than treating the sender's physical credit readiness as the bridge's application readiness.
- Early-credit/Retry owner checks wait for physical arrival and prove which owner reissues first, rather than assuming sender acceptance updates the DUT counter in the same clock.
- Write completion is checked against physically transmitted packets, separately from later consumption of the Home receive FIFO; both data packet identities and final completion are still checked.
- UC refill sends CompAck only after both data beats, retaining the local 4-cycle hit-latency assertion.
- Late-prefetch tests use the physical RX packet arrival to close the merge window; sender acceptance is no longer used as that boundary.

Initial migration failures were used to correct the fixture/observation boundaries, not to change MSHRCtl/MainPipe/Directory or weaken data/identity assertions. Logs and all intermediate diagnostics remain under temp/downstream-copy. Step 3 has not yet been declared full-unit verified.

Latest targeted evidence:

- step3-link-wire-verified.log: **5/5 pass**, including the independent fixed-bit-position REQ format check, both credit-return modes and existing link activation/credit tests.
- step3-write-wire-verified.log: the corrected physical-write completion monitor passes.
- step3-v3-fix-order/credit/mmio-retry/uc/late/coherence-cold logs: all commands exit 0; the full nine-case MMIO Retry suite passes.
- step3-boundary-wire.log: **8 tests, 7 pass / 1 expected failure**. CMO ×3, legacy ×1, sysco ×2 and the new early-flush four-phase test pass. The remaining failure is exactly first beat (0, 0x1111) received but second beat (1, 0x2222) missing; there is no RX format/namespace assertion.
- Earlier compatibility/logging/layout diagnostics are retained as intermediate evidence and are not reported as green acceptance. No production control equation was altered to make the migrated tests pass.

Post-commit full unit will execute **336 tests** (the previous 332 plus three Link tests and the early-flush case). It must retain every previous case and remove exactly the legacy/sysco three failures, leaving only physical MMIO. Evidence paths: step3-unit.log, step3-unit-source-hashes.json, step3-unit-summary.json.

### Step 3 full-unit fixture correction

The first post-commit full unit at 2c48dca reported 53 suites / 336 tests, 333 passed / 3 failed. Besides the expected MMIO failure, PrefetchArbitrationSpec held=false/true failed because its observation harness inherited L2Cache directly and was missed by the constructor-based physical-fixture migration. The failure-set check correctly rejected that run; it is not an accepted checkpoint.

Only the test harness now inherits L2CacheCreditHarness and observes the same real PBOP/prefetch arbitration signals through chiseltest.experimental.observe. Both original scenarios and all assertions remain. Targeted rerun: 2/2 passed, step3-prefetch-fixture-final.log. No production RTL changed for this correction. A test-only follow-up commit is followed by a complete full-unit rerun against the accepted step2 failure set, still requiring only MMIO to remain.

### Step 3 accepted corrected checkpoint

The corrected full unit after e93ead1 completed **53 suites / 336 tests, 335 passed and exactly one expected physical MMIO failure**, 3260.43 s. The failed PBOP observation-fixture run is superseded, not hidden. The comparison against the accepted step2 report has no new failures, missing cases, skipped cases or source-hash changes. Evidence: step3-unit-fixed.log, step3-unit-fixed-source-hashes.json, step3-unit-fixed-summary.json.

## Step 4: MMIO two-packet receive storage

- Each existing MMIO read entry now owns a two-entry CHIDAT receive queue, replacing its single holding register. Depth equals the two packets required by the existing 64B / 256-bit extension; TX queue depths and controller capacities are not enlarged.
- **SPEC: IHI0050E.b §14.2.1:** a previously issued physical credit guarantees acceptance. Both legal data packets can be accepted while the upstream stalls or ReadReceipt/RespSepData has not yet arrived.
- Enqueue uses matching valid/ready qualification for the waiting read context. Context ID/node/trace checks, fail-fast DataCheck handling and per-packet Poison/DERR mapping are retained.
- Upstream delivery uses the same receipt/completion conditions on the queue head; the queue pops only on actual upstream acceptance. Existing DataID normalization, response error precedence, readMask completion and request ownership/state transitions remain. A new-request assertion verifies no unconsumed data remains in a reused entry.
- New MMIORXBufferSpec sends two separated data packets in reverse DataID order before completion/receipt and holds upstream ready low. It checks both packets retained, stable held payload, separate Poison error mapping, ID/node/trace context and empty/idle after consumption.
- New test fails on the old single register's second-packet ready; corrected buffer plus existing MMIOBridgeSpec passes **18/18**, step4-rx-related-v2.log. The independent raw physical back-to-back regression changes from missing second beat to **1/1 PASS**, step4-physical-mmio.log. No input timing gap is added to that physical regression.
- RXRSP/RXDAT controller copying was not required: the existing cacheable receive path remains, and MMIO's per-request two-packet storage closes the actual backpressure gap.

Final-source preflight passed: **54 suites / 337 tests, 337 passed**, no missing/skipped/unexpected cases or source-hash changes. Independent integration passed **2 suites / 23 tests**; elaboration passed. Evidence: step4-preflight-unit.log/summary, final-preflight-integration.log/result, final-preflight-elaboration.log/result. The Step 4 commit and mandatory post-commit full unit remain before merge review; this is the final pre-commit green checkpoint.

## Historical branch acceptance checkpoint

- Branch checkpoint `4750701`: **54 suites / 337 tests, 337 passed, 0 failed**, approximately **60 min 5 s**. The JUnit case set matches the 54/337 preflight; source hashes match the tested snapshot.
- Post-commit `make test-integration`: **2 suites / 23 tests passed**, exit 0. Post-commit `make verilog`: exit 0; `build/L2Cache.sv` generated.
- Final logs/results: `final-unit.log`, `final-unit-result.json`, `final-unit-summary.json`, `final-integration.log`, `final-integration-result.json`, `final-elaboration.log`, `final-elaboration-result.json`.
- README and Plan now record 54/337, integration 23/23 and elaboration. Historical 47/304 remains an explicitly labeled prior baseline.
- Merge and push required separate confirmation at that branch checkpoint; the subsequent merge was explicitly authorized and completed as recorded below.

## Main release gate after merge

- Authorized merge: `git merge --no-ff downstream-copy`, main `881e3ef` plus branch `b388b18`, no conflicts. Merge commit and current RTL reference (`rtlCommit`): **`47dcd9210b329bfcae01b12a4a58c735ee1bc18c`**.
- Every command below was freshly executed in `/Users/pure/Projects/work/AnserL2` on main, strictly in order. Branch logs were not substituted.

| command | main result | wall time | log |
| --- | --- | --- | --- |
| `make unit` | **54 suites / 337 tests, 337 passed, 0 failed, 0 skipped** | 3513.25 s (58 min 33 s); test runtime 58 min 22 s | `main-unit.log` |
| `make test-integration` | **2 suites / 23 tests, 23 passed, 0 failed** | 972.12 s | `main-integration.log` |
| `make verilog` | **PASS**, `build/L2Cache.sv` generated | 7.15 s | `main-elaboration.log` |

All logs, independent JUnit reports and command metadata are preserved in `/Users/pure/Projects/work/temp/downstream-copy/`. `main-release-acceptance.json` verifies counts, zero skipped/missing cases, equality with the branch case set and unchanged RTL/test/build hashes from `main-merge-source-hashes.json`. All three command exit codes are zero. README and Plan now use the merge commit, main counts and main logs; branch/history evidence remains distinct.

The downstream microarchitecture docs' `rtlCommit` pointers are updated to `47dcd92` in docs-repository commit **`bc24deb`**. Legacy module paths and all document bodies are retained; the active DownstreamContract and MMIOBridge pages are marked draft because their older prose still needs separate synchronization. All 12 pre-existing file changes from other windows are preserved byte-for-byte. The full docs checker exits 1 with **15 existing findings**, down from 18, and no new finding; its before/after logs and `main-docs-metadata-verification.json` are retained separately from the three passing main RTL gates.

## Remaining work

- Request separate authorization for a normal push of main; disclose the existing documentation-check findings above. No push or force push has been executed.

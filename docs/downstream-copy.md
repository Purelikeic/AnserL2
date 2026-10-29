# Downstream controller copy manifest

Status: **RXSNP copied; 9 directed tests and 127 related tests pass.**

## Scope and baseline

- Task worktree: `/Users/pure/Projects/work/AnserL2-downstream-copy`, branch `downstream-copy`, based on clean `main@881e3ef`.
- Source worktree `/Users/pure/Projects/work/AnserL2` remains on main and is not modified by this task. No push.
- Reference: CoupledL2 `kunminghu-v2@101b7955c256286de81b8dfeaf0a67f14574422d`, `src/main/scala/coupledL2/tl2chi/`.
- Frozen: L2Slice, MSHRCtl, MainPipe, MSHR, Directory/storage, upstream Compact CHI, ECC/DFT/MBIST.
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
| TXREQ | `TXREQ.scala` | `chi/TXREQ.scala` | TaskBundle → CHIREQ before reference FIFO; status/ID/address/SAM mapping | CMO boundary regression prepared | Snapshot/diff saved; replacement not started |
| TXDAT | `TXDAT.scala` | `chi/TXDAT.scala` | Task/data types, widths and IDs; retain reference task FIFO and two beat FIFOs | Existing downstream suites; new directed tests pending | Snapshot/diff saved; replacement not started |
| TXRSP | `TXRSP.scala` | `chi/TXRSP.scala` | TaskBundle/ID/status/block-port mapping; retain unified reference FIFO | DownstreamCopyTXRSPSpec prepared | Snapshot/diff saved; replacement not started |
| LinkLayer | `chi/LinkLayer.scala` | `chi/LinkLayer.scala` | Local parameters/message types; preserve FSM, L-Credit, syscoreq/syscoack | Existing LinkLayerSpec; new physical-boundary tests prepared | Snapshot/diff saved; replacement not started |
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

The public RXSNP ports are unchanged, so L2Slice wiring remains byte-identical. Its adapter computes:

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
- **SPEC: IHI0050E.b §13.10.17, Table 13-12:** CleanShared = 0x08, CleanInvalid = 0x09, MakeInvalid = 0x0a. The active aliases remain to fix in the integration step.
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

## Remaining work

- RXSNP related validation completed; commit `14aa7cf` contains only this controller, its tests and manifest.
- Other known-issue failures are now reproduced before modifying their production paths.
- Copy the four remaining mandatory controllers, compiling/testing/committing each separately.
- Integrate CMO constant aliases, observation-only TX legacy ports, sysco admission/flushDone exit, and MMIO RXDAT buffering.
- Run make unit + make test-integration + elaboration; record fresh counts/logs and update README/Plan. No new full-unit result is claimed yet.

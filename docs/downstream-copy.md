# Downstream controller copy manifest

Status: **STOPPED at the RXSNP copy boundary; no production RTL changed.**

## Scope and baseline

- Allowed work: downstream CHI E.b TXREQ, TXDAT, TXRSP, RXSNP, LinkLayer and the explicitly listed boundary integration fixes.
- Frozen: L2Slice, MSHRCtl, MainPipe, MSHR, Directory/storage, upstream Compact CHI, ECC/DFT/MBIST.
- Source worktree: `/Users/pure/Projects/work/AnserL2`, clean `main@881e3ef` at task start.
- Task worktree: `/Users/pure/Projects/work/AnserL2-downstream-copy`, branch `downstream-copy`, based on `881e3ef`.
- Reference: CoupledL2 `kunminghu-v2@101b7955c256286de81b8dfeaf0a67f14574422d`.
- Recorded full-unit baseline: **47 suites / 304 tests, 304 passed**, 45 min 8 s, at `8f741d1a41aabb853ca70a5e40395a17bc869448`.
- Baseline evidence: `../temp/make-unit-8f741d1.log`, `.head`, `.exit` (`0`). Between that tested commit and task base `881e3ef`, only README changed. This is an existing regression record, **not a newly executed full regression**.
- New artifacts: `/Users/pure/Projects/work/temp/downstream-copy/`. Reference sources, hashes, source diffs and logs are preserved.
- Manual: `../docs/guide/amba-chi-architecture-specification.pdf`, cover identifies **ARM IHI 0050E.b (ID081621)**. Fresh text extraction: `../temp/downstream-copy-IHI0050Eb.txt`. The pre-existing `../temp/chi-spec.txt` identifies Issue G and is not used as normative evidence here.

## Controllers

All reference paths below are relative to `src/main/scala/coupledL2/tl2chi/` at the reference commit. All current paths are relative to `src/main/scala/anserl2/`.

| controller | reference file | current file | adapter / copy differences to resolve | tests | status |
| --- | --- | --- | --- | --- | --- |
| TXREQ | `TXREQ.scala` | `chi/TXREQ.scala` | Constructor/package/parameters; map TaskBundle to CHIREQ before the reference CHIREQ FIFO; map pipe status/txTarget and ID/address/SAM fields; preserve reference FIFO and reservation equations | Existing downstream Slice suites; new CMO regression remains to write | Reference snapshot + baseline diff saved; replacement not started |
| TXDAT | `TXDAT.scala` | `chi/TXDAT.scala` | Constructor/TaskWithData/DSBlock fields and ID widths; retain reference task FIFO plus **two beat FIFOs**, selection and handshake; current full-block data FIFO and offset-priority serializer differ from reference; retain E.b transport DataCheck/Poison mapping | Existing downstream Slice suites; controller-directed beat/stall tests remain to write | Reference snapshot + baseline diff saved; replacement not started |
| TXRSP | `TXRSP.scala` | `chi/TXRSP.scala` | Map TaskBundle fields, node IDs, pipe status and block ports; retain **one unified reference FIFO**; current pipeActive bypass and MSHR-only FIFO are behavior differences to remove by copying | New simultaneous-source/no-unhandshaken-enqueue/stable-valid regressions remain to write | Reference snapshot + baseline diff saved; replacement not started |
| RXSNP | `RXSNP.scala` | `chi/RXSNP.scala` | Address/TaskBundle/MSHRInfo/state names are field mappings; `wbbInfo` and `nestedPending` have **no reference counterpart**; reference combinational stall gating conflicts with task rule 4 | `DownstreamCopyRXSNPSpec`: 3 tests, 2 passed / 1 expected failure | **BLOCKED: decision required before copying** |
| LinkLayer | `chi/LinkLayer.scala` | `chi/LinkLayer.scala` | Constructor/message widths/parameter ports; retain link FSM, credit algorithms, syscoreq/syscoack; sysco admission and flushDone exit wiring belong outside copied controller; nonblocking RXDAT needs a separate boundary solution for MMIO | Existing `LinkLayerSpec`; new legacy/sysco/MMIO physical-link regressions remain to write | Reference snapshot + baseline diff saved; replacement not started |
| RXRSP | `RXRSP.scala` | Existing receive path in `L2Slice.scala` / `L2Cache.scala` | No need for copying established; frozen core is not changed | Directed receive-path tests remain to write | Snapshot only; decision deferred at stop |
| RXDAT | `RXDAT.scala` | Existing receive path in `L2Slice.scala` / `L2Cache.scala` / `MMIOBridge.scala` | No need for copying established; a boundary buffer may be needed to honor already issued credits while MMIO stalls | Back-to-back 64B MMIO regression remains to write | Snapshot only; decision deferred at stop |

`source-hashes.json` records SHA-256 for each of the five mandatory reference/current files. `*-baseline.diff` contains the complete reference-to-baseline diff; these are inspection artifacts, not candidate interface-only patches.

## Stop evidence: RXSNP valid contract

The task simultaneously requires:

1. Copy reference valid/ready, queues, priorities and FSM without rewriting behavior (rules 1 and 2).
2. Never withdraw an asserted valid before handshake (rule 4).
3. Use reference RXSNP without the custom held path (known issue 5).

Reference `RXSNP.scala:112-115` is:

```scala
val stall = reqBlockSnp || replaceBlockSnp || cmoBlockSnp
io.task.valid := rxsnp.valid && !stall
io.task.bits := task
rxsnp.ready := io.task.ready && !stall
```

Its depth-2 queue is at reference lines 37-40. `stall` can change while the head is queued: for example, a matching MSHR asserts `w_grantfirst && blockRefill` (reference lines 57-62). No reference output register freezes the offered task or stall condition.

| cycle / condition | queued head valid | stall | task.ready | reference task.valid | task handshake |
| --- | --- | --- | --- | --- | --- |
| Offered but stalled by consumer | 1 | 0 | 0 | 1 | 0 |
| Matching conflict appears | 1 | 1 | 0 | 0 | 0 |
| Conflict clears | 1 | 0 | 0 | 1 | 0 |

The second row withdraws a previously offered valid without a handshake. Keeping this equation preserves reference behavior but violates the literal internal valid requirement. Adding a held/skid/output FIFO or freezing conflict changes the required control behavior, so it cannot be silently treated as a field mapping.

The reference characterization test uses a **minimal handshake witness**, copying only the queue/handshake equations with `stall` supplied as an input. It is not the full reference module and does not prove that a particular trace occurs in CoupledL2's complete system. It proves the behavior under the stated interface trace; no invariant excluding that trace has been established for AnserL2.

## Additional interface differences that cannot be dropped

- Current `chi/RXSNP.scala:20`: `wbbInfo` contains independent live upstream WriteBackFull contexts. Current lines 66-68 add matching WBBs to `conflict`. Reference `RXSNP` has only `rxsnp`, `task` and `msInfo`. Ignoring WBB or folding it into reference `stall` changes admission behavior; neither is merely renaming a field.
- Current `chi/RXSNP.scala:21` and lines 150-155: `nestedPending` reserves the victim owner while a nested snoop is pending. Reference has no such port. `L2Slice.scala:347-348` feeds it into `MSHRCtl.nestedSnoopPending`.
- `MSHRCtl.scala:128-130` uses that input to suppress retirement; lines 632, 770, 805 and 844 also use it to suppress victim/replay progress. Tying the port to zero is an ownership behavior change. Inventing a new side adapter for this reservation would need an explicitly reviewed exception and tests; no such adapter was implemented.

## SPEC clauses and their limits

- **SPEC: IHI0050E.b §13.10.17, Table 13-12 (13-421):** CleanShared = `0x08`, CleanInvalid = `0x09`, MakeInvalid = `0x0a`. Active aliases in `CompactChi.scala:53-55` currently differ; `chi/Opcode.scala` already has the E.b encodings. No constants were changed at this stop.
- **SPEC: IHI0050E.b §13.10.17, Table 13-15 (13-425):** SnpShared = `0x01`, used as the directed test's input.
- **SPEC: IHI0050E.b §14.2.1 (14-445):** a transmitter needs an L-Credit per flit; the receiver guarantees acceptance for all issued credits; a credit cannot be used in its arrival cycle. This constrains physical-link/legacy/MMIO integration. The RXSNP test starts after link acceptance and does not claim to test physical credit accounting.
- **SPEC: IHI0050E.b §15.2 and §15.2.1 (15-467):** four-phase sysco handshake; cache-enabling transactions wait for SYSCOACK; the RN drains required Reads/CopyBack/snoop data before deasserting SYSCOREQ. Current `L2Cache.scala:234` drives exitco from flush directly; that integration fix remains pending.
- E.b does **not** specify the internal Chisel `Decoupled[TaskBundle]` interface or require its valid persistence. The persistence requirement in this report comes from **task hard rule 4**, not an invented SPEC clause. E.b does not decide whether to exempt this internal interface or add state outside the copied controller.

## Directed test results

Command (from task worktree):

```sh
mill anserL2.test.testOnly anserl2.DownstreamCopyRXSNPSpec
```

Production RTL: unchanged `881e3ef`. Source and test compilation succeeded. LSP diagnostics: none recorded.

| test | result | evidence / purpose |
| --- | --- | --- |
| Keep an offered task valid when matching MSHR conflict appears | PASS | Current held behavior meets hard rule 4 in this trace |
| Deliver one accepted snoop exactly once across new conflict | **FAIL, expected pre-fix** | One input handshake produces **2** task handshakes; both carry TxnID 37. Reproduces known issue 5 |
| Demonstrate reference valid withdrawal before handshake | PASS (characterization) | Minimal reference witness changes valid 1 → 0 when stall rises while ready remains 0; contradicts hard rule 4 if applied here |

Counts: **1 suite / 3 tests; 2 succeeded, 1 failed; no aborted suites**. Test runtime 1.483 s; build + test command 16.43 s; exit code 1.

Log: `../temp/downstream-copy/rxsnp-baseline.log`.
Command/result metadata: `../temp/downstream-copy/rxsnp-baseline-result.json`.

There is **no post-fix pass**: no behavior change was authorized under the conflicting requirements. No test was deleted, ignored or weakened to make this result pass.

## Decisions required to resume

| option | required decision | risk / follow-up |
| --- | --- | --- |
| Preserve reference internal handshake | Explicitly exempt RXSNP `task` from the no-withdrawal rule; decide how WBB blocking and nested-owner reservation may be provided by a separate boundary adapter | Must prove interaction with frozen RequestArb/MSHRCtl; no claim that E.b alone validates the adapter |
| Preserve persistent task valid | Explicitly allow a stateful RXSNP output/ownership adapter, or a reviewed change to RXSNP control beyond field mapping | Extra state and admission/ownership timing differ from reference; must prevent duplicate delivery and owner reuse |
| Keep all current constraints | Leave copy blocked | Both reference control preservation and persistent internal task valid cannot be assumed under the demonstrated trace |

No option was selected or implemented by the agent. None authorizes changes to the frozen core/upstream without a separate explicit scope decision.

## Remaining work

- Step 0: clean baseline verified, branch/worktree created, historical baseline recorded, manifest and exact reference snapshots saved.
- Step 1: only RXSNP pre-fix failure and the boundary-contract evidence completed. The other five known-issue categories have **not** received new failing tests.
- Step 2: **0/5** production controllers replaced or committed.
- Step 3: CMO constants, TX legacy observation taps, sysco admission/exitco sequencing, and MMIO RXDAT buffering remain unfixed.
- Step 4: `make unit`, `make test-integration`, elaboration and README/Plan completion updates were **not run/performed** after the stop. Do not report the historical 47/304 result as validation of this new branch.
- No push, no history rewriting, no core/upstream edits, no temporary artifacts deleted.

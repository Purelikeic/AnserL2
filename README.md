# AnserL2

AnserL2 is a standalone, non-Diplomacy L2 cache written in Chisel. It presents a Compact CHI interface to the upstream L1D, L1I and PTW agents and drives an AMBA CHI Issue E.b interface downstream.

AnserL2 keeps its existing TaskBundle, L2Param-equivalent CacheParams, MSHR and MainPipe structure. The active downstream path is the copied CoupledL2 CHI stack under `src/main/scala/anserl2/chi`: E.b Message/Opcode definitions, NetworkLayer SAM, LinkLayer flit/credit/sysco control, and TXREQ/TXDAT/TXRSP/RXSNP controllers. The top-level `io.chi` port is the downstream physical CHI link. Storage ECC, DFT and MBIST are off; CHI DataCheck and Poison remain transport fields.


## Current status

The repository is at an initial RTL development complete milestone. The current baseline covers:

- Compact CHI request, event, response, data and snoop transport;
- CoupledL2 CHI Message/Opcode/NetworkLayer/LinkLayer stack with physical flit, flit-valid, L-Credit and sysco signals;
- copied CoupledL2 downstream TXREQ/TXDAT/TXRSP/RXSNP control with AnserL2 TaskBundle field mapping;
- ECC, DFT and MBIST disabled; CHI DataCheck and Poison retained;
- four cache slices with directory and DataStorage;
- non-blocking MSHR and refill handling;
- SC/UC/UD cache state tracking and upstream client tracking;
- victim capture, WriteBackFull, CopyBackWrData and NDERR victim deallocation;
- Compact CHI upstream snoops and AMBA CHI downstream snoops;
- AMBA CHI E.b RetryAck and P-Credit ownership;
- multi-entry MMIOBridge with namespace routing, downstream arbitration and ordered (`Order=1/2`) ReadNoSnp gated by ReadReceipt;
- address-table SAM for downstream TgtID (`ChiParams.sam`, default single Home);
- downstream DAT DataCheck/Poison generation and checking;
- DRRIP replacement with internal retry-way exclusion;
- PBOP physical prefetch training and terminal feedback;
- Optional ChiselDB PBOP observability (`make verilog-chiseldb`); the generated DPI/SQLite writer records train/issue/feedback rows without entering control logic;
- critical-beat early restart with partial/full replay and shared response DBID lifetime;
- ChiselTest unit, slice and top-level regressions;
- the `l2-test` Compact CHI Verilator frontend as a submodule (not wired into any Makefile gate; see [Native tester](#native-tester)).

The current default L2 geometry is 1 MiB total, four slices, eight ways, 512 sets per slice, 64-byte lines, two 32-byte data beats, 16 MSHRs per slice and eight WriteBackBuffer/Snoop reservation entries per slice.

The following capabilities remain outside the current implementation scope:

- Atomic/AMO transactions;
- WriteUnique and upstream exclusive requests;
- Tag ECC and full data ECC acceptance;
- non-zero `Order` on cacheable requests (MMIO accepts 0/1/2), and Link Layer ordering;
- VBOP and the virtual-address/TLB prefetch path;
- ChiselDB runtime performance collection requires a simulator linked with the generated DPI writer and a workload; no performance number is claimed by elaboration alone;
- complete formal protocol signoff or global architectural acceptance;
- performance qualification against another L2 implementation.

Upstream `wayValid`/`way` fields remain in the Compact CHI bundles for interface compatibility, but are currently ignored. Replacement is owned by the L2 DRRIP policy. The `vaddr` sideband is reserved for future virtual prefetch integration; the current PBOP path is physical.

## Repository layout

```text
src/main/scala/anserl2/
  L2Cache.scala              Top-level routing, Slice arbitration and MMIO merge
  L2Slice.scala              Per-slice integration
  Directory.scala             Tags, metadata, occupancy and DRRIP selection
  DataStorage.scala           Cache-line data array
  MSHRCtl.scala               MSHR state, replay, refill, retry and victim control
  MainPipe.scala              Directory/data side effects and transmit task creation
  RequestBuffer.scala         Request buffering, conflicts and prefetch merge
  WriteBackCtl.scala          WBF/Snoop reservation and data ownership
  UpstreamRespCtl.scala       Compact CHI response DBID ownership
  MMIOBridge.scala            Non-cacheable multi-entry forwarding
  CCHI*.scala                 Compact CHI channel adapters
  CHI*.scala                  Downstream AMBA CHI channel adapters
  chi/                       Copied CoupledL2 CHI message, link and downstream controllers
  compactchi/                  Reusable Compact CHI port and edge definitions
  prefetch/                    Physical PBOP implementation
  utils/                       Replacement and local helpers

src/test/scala/anserl2/         ChiselTest module and integration suites
l2-test/                        Adapted Compact CHI tester submodule (manual use only)
build.sc                        Mill modules and dependency declarations
Makefile                        Build, unit, RTL and integration targets
```

The protocol and module design notes are in the sibling `docs/` tree. The standalone Compact CHI tester has its own documentation at [l2-test/main/CompactCHI/README.md](l2-test/main/CompactCHI/README.md).

## Dependencies

### RTL and Chisel tests

The versions used by `build.sc` are:

- Scala 2.13.15;
- Chisel 6.7.0;
- Chisel compiler plugin 6.7.0;
- ChiselTest 6.0.0 for the test module;
- Mill as the build tool.

The local toolchain also needs a working JDK and GNU Make. Chisel invokes CIRCT `firtool` during SystemVerilog emission. The default Chisel tool download is version 1.62.1; on Apple Silicon, use a native firtool binary through `CHISEL_FIRTOOL_PATH` when the cached default binary cannot run natively.

### Native tester (manual use only)

The `l2-test` submodule builds a C++20 Verilator host and uses:

- Verilator 5.006 or newer;
- a C++20 compiler;
- CMake;
- Python 3 for independent checkers;
- `make`;
- LZ4 development headers and library for the native tester build.

Initialize the submodule before building it:

```sh
git submodule update --init --recursive
```

The RTL itself does not depend on Rocket-Chip, Diplomacy or a third-party cache library. CoupledL2 and the Compact CHI guide are design references; the implementation under `src/main/scala/anserl2` supplies its own protocol bundles, helpers and arbiters.

## Quick start

Run commands from the repository root.

```sh
# Compile the Chisel modules
make compile

# Run the daily unit scope (6 suites)
make unit-fast

# Emit SystemVerilog
make verilog

# Run Verilator assertion lint on the emitted L2Cache
make lint
```

`make verilog` writes `build/L2Cache.sv`. The generated files, logs and simulator objects are ignored by Git.

On macOS arm64, if the native firtool binary is installed in the Chisel cache, the Makefile selects it automatically. To select a different installation explicitly:

```sh
export CHISEL_FIRTOOL_PATH="$HOME/Library/Caches/org.chipsalliance.llvm-firtool/1.149.0/bin"
make verilog
```

The path must point to the directory containing `firtool`, not to the binary itself.

## Test targets

Scala test gates call Mill directly. Unit-gate counts/timings in the table below are historical; the integration row was rechecked after removing five redundant smoke cases. The full unit count and runtime have not been remeasured after this pruning. Native RTL/DPI acceptance has its own runner and JSON evidence below.

| Target | Scope | Suites / tests | Wall time (M-series, measured 2026-10-27; integration and unit 2026-10-28) | Use |
| --- | --- | --- | --- | --- |
| `make unit-fast` | explicit allowlist: `MainPipeSpec`, `MSHRCtlSpec`, `RequestBufferSpec`, `RequestArbSpec`, `CCHIRXREQSpec`, `prefetch.PBestOffsetPrefetchSpec` | 6 / 139 | ~6 min | daily development |
| `make unit-focused` | `unit-fast` plus `PrefetchConflictSpec`, `PrefetchArbitrationSpec`, `CompactChiIdLayoutSpec`, `L2CacheSpec`, `L2SliceSpec`, `EvictSpec`, `IndexedTreadleSpec` | 13 / 163 | ~17 min | commit gate |
| `make test-integration` | `L2CacheIntegrationSpec` + `CoreIntegrationSpec` (not in `unit-focused`) | 2 / 18 | 12 min 26 s (post-pruning recheck) | top-level integration |
| `make unit` / `make test` | every suite, including the slow top-level `L2CacheSpec`, `L2CacheIntegrationSpec` and `CoreIntegrationSpec` | **54 / 337** | **58 min 33 s** | release gate |

The release gates were rerun on `main` at merge commit **`47dcd92`** (`rtlCommit`): **54 suites / 337 tests, all passed**, independent integration **2 suites / 23 tests, all passed**, and `make verilog` elaboration passed. The unit log reports 58 min 22 s of test runtime; the complete `make unit` command took 58 min 33 s. Main logs are `../temp/downstream-copy/main-unit.log`, `main-integration.log` and `main-elaboration.log`. `main-release-acceptance.json` and `main-merge-source-hashes.json` in that directory bind the results to the merged source; no RTL/test/build source changed during the gates. This validates the E.b behavior covered by the tests and does not claim cycle equivalence with the reference implementation.

The earlier `downstream-copy` checkpoint at `4750701` passed the same 54/337 cases in about 60 min 5 s; its `final-*.log` files remain as branch evidence. The historical 47-suite / 304-test baseline remains at `../temp/make-unit-8f741d1.log`.

`unit` now includes `L2CacheSpec`, which the removed `run-units.py` used to exclude; that and the new `L2CacheIntegrationSpec` account for the change from the old 46 / 296.

The `SlowTest` and `FocusedTest` tags in `src/test/scala/anserl2/TestTags.scala` are kept for ad hoc filtering (`mill anserL2.test -l SlowTest`); no gate depends on them.

`L2CacheIntegrationSpec` retains sixteen protocol scenarios. Five older read/refill, replacement, Snoop, prefetch and MMIO smoke cases were removed because the retained protocol/Core loops check those paths with complete data and transaction obligations rather than output existence. The prefetch scenario explicitly checks a demand hit with exact returned data and no new downstream request before exercising Home Snoops. Retry, separated responses, errors, backpressure and resource-lifetime tests remain enabled:

- CMO: `CleanShared` on a dirty line → `WriteCleanFull` + `CopyBackWrData` → `CleanShared` → `CompCMO`; then `CleanInvalid` → `Evict` → `CleanInvalid` → `CompCMO`, checked by a real miss.
- Dirty victim: `WriteBackFull`, `CopyBackWrData` only after `CompDBIDResp` (DataID 0/2, TxnID = DBID), refill held until the victim leaves.
- Refill `CompAck` to `CompData.HomeNID` with TxnID = `CompData.DBID`; `SnpSharedFwd` on SC (`SnpRespFwded`) and UD (`SnpRespDataFwded`, SC_PD) with DCT `CompData` to `FwdNID`.
- Ordered MMIO: `ReadReceipt` gates upstream data and the next `ReadNoSnp`; ordered `WriteNoSnpFull` completes with `DBIDRespOrd` + `Comp`; TgtID from a two-row SAM with `homeNodeId` fallback.
- RetryAck/PCrdGrant: owners in two Slices, an early credit held until its owner retries, a credit from another SrcID left unmatched, and a dirty `WriteBackFull` reissued with `AllowRetry=0` and the granted `PCrdType`.
- Clean victims: `WriteEvictOrEvict` answered by `Comp` (victim `CompAck` to the DBID, no data) or by `CompDBIDResp` (clean `CopyBackWrData`).
- `SnpUniqueFwd`: UD and SC lines invalidate and forward with DCT (`FwdState` UD_PD / UC); a miss answers `SnpResp_I` with no DCT.
- Cross-Slice contention: four Slices and MMIO behind stalled `downReq`, `upDat`, `downTxRsp` and `downTxDat`; every flit arrives once with its own TxnID and data.
- Core EVT: `WriteBackFull` → `CompDBIDResp` → Core `CopyBackWrData` installs UD in L2; `Evict` → `Comp` drops the Core client, so a later Home Snoop is answered without an upstream Snoop.
- Upgrades: `ReadUnique` on SC and `MakeUnique` on a miss go downstream with CompAck; a Home `SnpUnique` then becomes `SnpToInvalid` and the Core's dirty `SnpRespData` goes to Home.
- Non-forwarding Snoops on dirty lines: `SnpOnce`, `SnpCleanShared`, `SnpShared`, `SnpClean` and `SnpUnique` responses from L2 state, and `SnpShared` → `SnpToShared` → Core `SnpRespData_SC_PD` with the Core data kept in L2 as SC.
- Separated refill: `DataSepResp` + `RespSepData` in either order; `CompAck` waits for both and uses the `RespSepData` SrcID/DBID.
- Refill errors: `RespErr=DERR` or Poison reaches the Core as DERR and the line stays marked; `NDERR` reaches the Core as NDERR and nothing is installed.
- Stash: `StashShared`/`StashUnique` refill without CompData; `CompStash` only when `ExpCompStash=1`, also on a hit.
- Prefetched line: no upstream response, a repeated prefetch is dropped, and Home `SnpShared`/`SnpUnique` downgrade and invalidate it without an upstream Snoop.
- Nested victim Snoop: Home `SnpUnique` hits a dirty victim waiting for `CompDBIDResp`; L2 returns `SnpRespData_I_PD` from the WriteBackBuffer, then completes the writeback with `CopyBackWrData_I`.

`CoreIntegrationSpec` is the minimal Core ↔ L2Cache ↔ Home loop from the integration contract (`docs/l2cache/CoreIntegration.md`): all sidebands tied off and the first request issued after `resources.ready`; ReadShared miss with CompAck on both sides; Home `SnpUnique` → `SnpToInvalid` → Core `SnpResp` → Home `SnpResp`; MMIO `ReadNoSnp` bypass; boundary assertion for an unsupported opcode.

Not covered at the top level: Snoop/refill races and other same-line victim-race interleavings, PBOP-generated prefetches, and `flush`.

To run one suite directly:

```sh
mill anserL2.test.testOnly anserl2.L2CacheSpec
mill anserL2.test.testOnly anserl2.prefetch.PBestOffsetPrefetchSpec
```

### Native tester

The C++20 `l2-test` host drives `NativeTestTop` through its real E.b link. Native port/prefetch/resource observations come from `events.sqlite`; independent stimulus, online architectural/resource checks, terminal storage snapshots, offline models and exact VCD alignment remain required. CHIron adds an independent physical-flit audit and requires zero inflight transactions; it does not replace the data/coherence scoreboards.

```sh
make test-chiseldb                 # small real RTL → DPI → SQLite integration
make native-test                  # elaborate, Verilator, finite regression and CHIron
# Reuse a current VCD binary without rebuilding (output must be new):
python3 -B src/test/test-native.py --output build/native-another-run
```

CHIron headers are read from the independent `../CHIron` checkout (override `CHIRON_ROOT` in `l2-test`); its sources are not modified. The default native set uses seed 42: read/upgrade with Retry and separated upper-beat-first responses, dirty Snoop/DCT, dirty/clean victim branches, CMO/WriteBack/MMIO actions, a 1300-demand PBOP learning stream, and ordered-MMIO random action segments. This is bounded coverage, not Core/DiffTest, full errors or arbitrary same-line overlap acceptance. All results, SQL databases, VCDs and negative-test evidence stay under ignored `build/`.

Scala defines the hardware and observation sites; C++ owns cycle driving and online scoreboards; Python runs independent offline checks on SQLite and waveforms. These layers do not derive expected data from DUT output.

## Generated outputs and cleanup

All generated RTL, Verilator objects, native binaries, traces, logs and acceptance records are placed below `build/` unless a target or environment variable supplies another path.

```sh
make clean
```

`make clean` removes the complete `build/` directory, including saved performance and acceptance evidence. Copy any evidence you need before running it. No generated output is required to compile the source again.

## Performance baseline

A single-seed sustained Compact CHI baseline was recorded under `build/performance-baseline.{md,json}` by the native tester. Those files are not in the current `build/`, and the targets that produced them were removed, so the baseline cannot be regenerated with the current Makefile. This is a known gap from retiring the native tester, not a neutral change: there is currently no throughput evidence for the RTL at HEAD.

The baseline measures stream, low-memory-latency stream, same-set conflict and mixed CMO/writeback/MMIO traffic. It is a relative architectural baseline, not a frequency target or a comparison against CoupledL2.

## Design boundaries

The current implementation deliberately keeps several boundaries explicit:

- downstream AMBA CHI data and response semantics are separate from upstream Compact CHI semantics;
- MSHR state owns cross-channel transaction progress; channel serializers own only Flit handshakes and encoding;
- WriteBackFull and reverse-Snoop data share the WriteBackBuffer reservation pool;
- MMIO uses an independent multi-entry bridge and a shared RetryOwnerCtl namespace;
- physical PBOP is implemented; virtual prefetch and TLB integration are reserved;
- upstream `wayValid`/`way` are accepted as fields but ignored, so DRRIP owns replacement selection;
- `vaddr` is currently a reserved sideband and is not used by the physical PBOP decision path;
- early restart sends the critical refill beat before the remaining beat while keeping full refill installation, DBID lifetime and owner release tied to complete transaction progress.

The repository is a functional RTL baseline with bounded regression evidence. It is not a complete implementation of every Compact CHI, AMBA CHI or processor memory-ordering feature.

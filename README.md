# AnserL2
Standalone L2 RN cache with a Compact CHI upstream boundary and CHI Issue E.b
downstream control derived from CoupledL2.

## Build

This repository uses standalone Chisel modules and does not depend on Rocket-Chip or Diplomacy.

```sh
mill anserL2.compile
mill anserL2.test.test
mill anserL2.runMain anserl2.Elaborate
```

Run these commands from the repository directory. `Elaborate` writes SystemVerilog
under `build/`, which is ignored by Git.

Chisel 6.7.0 requests firtool 1.62.1 by default. The cached macOS binary for that
version is x86_64; it cannot start on an arm64 host without x86 emulation. If a
native firtool is installed, select its **bin directory** explicitly. The Makefile
selects cached native 1.149.0 automatically on macOS arm64 when present; an explicit
`CHISEL_FIRTOOL_PATH` environment variable or Make override takes priority. Direct
Mill commands still require the environment setting. For example, with the native
1.149.0 binary available in the macOS Chisel cache:

```sh
export CHISEL_FIRTOOL_PATH="$HOME/Library/Caches/org.chipsalliance.llvm-firtool/1.149.0/bin"
mill anserL2.runMain anserl2.Elaborate
```

The elaboration options follow CoupledL2's `--disable-annotation-unknown` setting
so that newer firtool versions accept legacy Chisel Enum metadata. Hardware
assertions remain in the generated SystemVerilog. With firtool 1.149.0, the emitted
`build/L2Cache.sv` also passes Verilator 5.052 lint with assertions enabled:

```sh
verilator --lint-only --assert --top-module L2Cache -Wno-fatal build/L2Cache.sv
```

The ordinary ChiselTest suites use Treadle, including a small four-Slice
transaction smoke with a beat-by-beat scoreboard. The build entry points follow
the CoupledL2 Makefile layout:

```sh
make compile
make unit
make test
make verilog
make lint
```

`make unit` serializes all module/Slice suites (including the DRRIP transition
suite) and records the tested source digest under `build/unit-acceptance.json`.
For ordinary feedback, use the independent `make unit-fast` and
`make unit-focused` scopes; they write `unit-fast-acceptance.json` and
`unit-focused-acceptance.json` without overwriting the full artifact. Both record
selector, suites, source/runner digests, test count and unchanged flags.
`unit-focused` includes the real L2CacheSpec seam. Discovery retains both top
suites: ordinary `make unit` excludes them, focused includes L2CacheSpec, and
`make test` includes L2CacheSpec plus L2CacheRandomSpec.

The large Treadle top/Slice tests use `IndexedTreadle`, a test-only initialization
hook for ChiselTest 6.0.0's bundled scheduler. It preserves every ordered assigner
and uses a Vector rather than indexed List traversal. The stock evaluator,
register/memory behavior, test cycles and assertions remain unchanged; no jar or
local dependency cache is patched. IndexedTreadleSpec compares both schedules on
combinational evaluation, registers and synchronous memory. The slow
ReplacementPackageSpec and complete L2CacheSpec remain final-gate tests rather
than per-edit feedback.
`make test` runs the entire Mill test target, including both top-level transaction
suites, under the same exclusive verification lock. Treadle top tests are
intentionally small but can be slow.

Broader traffic uses the adapted [l2-test submodule](l2-test/main/CompactCHI/README.md)
against standalone generated SV. Run `make tester-foundation` before the finite
`deterministic-test`, `random-read-test`, `lower-snoop-test`, `victim-test`,
`node-actions-test` and `configured-node-test` profiles.
`make random-actions-test` uses the bounded mixed-operation fixture in
`l2-test/main/CompactCHI/config/random-actions.ini` (override `RANDOM_ACTIONS_INI`
or pass a command-line `TLTEST_INI`). It checks seeded legal action segments,
independent data/transport/storage and final resource drain, recording separate
`build/random-actions-acceptance.json`. This remains a limited serialized profile;
PBOP directed development stays closed and the global guard stays disabled.
For complete mixed-action diagnostics, run
`python3 l2-test/main/CompactCHI/replay-actions.py EXE SOURCE_RUN NEW_OUTPUT`.
It preserves accepted intent, seed and configuration in a versioned replay file,
runs the native/independent checkers and records diagnostic evidence. It replays
logical actions rather than forcing original cycles; optional `data-error` is
validation-only. Old read replay remains available.
`make pbop-stream-test` reproduces the fixed seed42, 1536-line first-access ReadOnce
stream using [the repository fixture](src/test/config/pbop-stream.ini). It builds
current SV/native code, requires fresh tester foundation evidence, runs the
independent checker with `--prefetch-training-coverage`, and records commands,
logs, source/tester/runner/configuration/SV/binary digests and trace evidence in
`build/pbop-stream-acceptance.json`. Every run uses a fresh trace directory.
It requires actual PBOP learning, completed issues, page-crossing suppression,
delayed-training drops, independent storage versions and resource drain.
This records bounded stream evidence. The complete module/Slice unit result
belongs to the frozen integration stage below; global acceptance remains unpublished.
`PrefetchConflictSpec` separately
checks bounded same-address demand-first drop, PBOP-first ReadShared merge and
merged NDERR recovery on the real top, with six-cycle DAT stalls and a twenty-cycle
resource drain. Two late-demand cases pause the second Home DAT beat after the
first has been accepted: normal PBOP installation serves the buffered ReadShared,
while denied PBOP installation forces a new demand acquisition. Neither produces
early demand training/data or prefetch feedback during the pause. DERR merge/late
cases mark only the first Home DAT beat, check DERR on both upstream beats and
retain independently expected stored bytes without an ECC error.
`PrefetchArbitrationSpec` is included in the focused selector and checks actual
external/PBOP contention on a top harness with observation-only ports: external
wins an unlocked selection, while a PBOP offer stalled by real Slice ingress
retains its identity when external traffic arrives. Distinct source, Unique,
TraceTag, downstream acquisitions/CompAcks, terminal feedback and resource drain
are checked. PBOP directed development closes against three finite criteria:
RetryAck with matching P-Credit preserves original/reissued identity and one
feedback; a demand after the first grant beat waits for later service; DERR
propagates with its data rather than using NDERR's zero-data/no-install behavior.
The integration acceptance freezes source/tester/runner/configuration and runs
focused, foundation, PBOP stream, existing native/topology matrix and one complete
module/Slice unit gate. External arbitration stops at the two cases above;
arbitrary Snoop/CMO/victim/Retry combinations belong to later random coherence
validation. The prior directed prefetch stage is historical evidence and is not a current acceptance gate.
focused 134/134, foundation 22/22, six native profiles at five seeds each, five
matrix cases, the production PBOP stream and one complete module/Slice unit gate
at 208/208. Directed PBOP case expansion stops here; actual defects receive minimal
regressions. Global acceptance remains guarded and VBOP/TLB stays deferred.

Current development aligns the prefetcher with CoupledL2: PBOP uses the physical
37-candidate table with `badScore=1`, s3 demand training and terminal Stash feedback.
VBOP remains unimplemented and deferred until its virtual/TLB boundary is defined;
its candidate table and `badScore=2` configuration are reserved. The current
plan is [Plan.md](../Plan.md).

`make global-test` remains a rejection guard with exit code 2. Finite profile and
module evidence do not publish full architectural acceptance. Prefetch address,
source and terminal checks are part of the new PBOP validation; historical
acceptance fingerprints from the simplified BOP do not validate new RTL.

Generated SV, logs and simulator objects stay under ignored `build/`. The Compact
CHI frontend preserves the tester's existing TileLink targets and does not add
a simulator-library dependency to the cache RTL.

ECC is deferred and is not an acceptance gate. Non-ECC CHI error encoding and
propagation follow the current RTL conventions; the supplied Compact CHI draft
leaves its RespErr section unspecified. MMIO uses the downstream E.b Retry-capable
contract: first requests use AllowRetry=1, RetryAck/PCrdType are retained through
the shared RetryOwnerCtl, and reissues use AllowRetry=0. The bridge is single-
outstanding and currently accepts Order=0 only; ReadReceipt sequencing is not
implemented. Split read completion and both downstream write completion forms are
supported.

The default storage configuration follows the design documents: 128 sets, 4 ways, 64-byte lines, two 32-byte beats, 16 MSHRs, and 8 WriteBackBuffer reservation entries.

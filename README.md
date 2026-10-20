# AnserL2

AnserL2 is a standalone, non-Diplomacy L2 cache written in Chisel. It presents a Compact CHI interface to the upstream L1D, L1I and PTW agents and drives an AMBA CHI Issue E.b interface downstream.

The implementation is based on the control and replacement structure of CoupledL2, with the upstream boundary rebuilt around Compact CHI. The RTL includes cache storage, directory state, MSHRs, victim/writeback handling, upstream snoops, downstream Retry/P-Credit handling, MMIO forwarding and a physical best-offset prefetcher.

## Current status

The repository is at an initial RTL development complete milestone. The current baseline covers:

- Compact CHI request, event, response, data and snoop transport;
- four cache slices with directory and DataStorage;
- non-blocking MSHR and refill handling;
- SC/UC/UD cache state tracking and upstream client tracking;
- victim capture, WriteBackFull, CopyBackWrData and NDERR victim deallocation;
- Compact CHI upstream snoops and AMBA CHI downstream snoops;
- AMBA CHI E.b RetryAck and P-Credit ownership;
- multi-entry MMIOBridge with namespace routing and downstream arbitration;
- DRRIP replacement with internal retry-way exclusion;
- PBOP physical prefetch training and terminal feedback;
- critical-beat early restart with partial/full replay and shared response DBID lifetime;
- ChiselTest unit, slice and top-level regressions;
- a standalone Compact CHI Verilator test frontend with independent protocol, storage and architectural checkers.

The current default L2 geometry is 1 MiB total, four slices, eight ways, 512 sets per slice, 64-byte lines, two 32-byte data beats, 16 MSHRs per slice and eight WriteBackBuffer/Snoop reservation entries per slice.

The following capabilities remain outside the current implementation scope:

- Atomic/AMO transactions;
- WriteUnique and upstream exclusive requests;
- Tag ECC and full data ECC acceptance;
- `Order` values other than 0 and ReadReceipt;
- VBOP and the virtual-address/TLB prefetch path;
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
  compactchi/                  Reusable Compact CHI port and edge definitions
  prefetch/                    Physical PBOP implementation
  utils/                       Replacement and local helpers

src/test/scala/anserl2/         ChiselTest module and integration suites
src/test/*.py                   Test selectors, acceptance records and verification runners
l2-test/                        Adapted Compact CHI tester submodule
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

The local toolchain also needs a working JDK, Python 3 and GNU Make. Chisel invokes CIRCT `firtool` during SystemVerilog emission. The default Chisel tool download is version 1.62.1; on Apple Silicon, use a native firtool binary through `CHISEL_FIRTOOL_PATH` when the cached default binary cannot run natively.

### Standalone Compact CHI integration tests

The `l2-test` submodule builds a C++20 Verilator host and uses:

- Verilator 5.006 or newer;
- a C++20 compiler;
- CMake;
- Python 3 for independent checkers;
- `make`;
- LZ4 development headers and library for the native tester build.

Initialize the submodule before using the integration targets:

```sh
git submodule update --init --recursive
```

The RTL itself does not depend on Rocket-Chip, Diplomacy or a third-party cache library. CoupledL2 and the Compact CHI guide are design references; the implementation under `src/main/scala/anserl2` supplies its own protocol bundles, helpers and arbiters.

## Quick start

Run commands from the repository root.

```sh
# Compile the Chisel modules
make compile

# Run the complete module/Slice unit scope selected by run-units.py
make unit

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

### ChiselTest

```sh
# Fast development scope
make unit-fast

# Focused scope, including the real L2Cache seam and prefetch conflict tests
make unit-focused

# Complete project Mill target, including top-level L2Cache suites
make test
```

`make unit`, `make unit-fast` and `make unit-focused` run `src/test/run-units.py`. The script serializes Mill execution under `build/verification.lock` and records source and runner digests in the corresponding `build/*-acceptance.json` file. The ordinary `unit` scope excludes the slow top-level `L2CacheSpec` and `L2CacheRandomSpec`; `unit-focused` includes the main top-level integration seam; `make test` runs the complete Mill test target.

To run one suite directly:

```sh
mill anserL2.test.testOnly anserl2.L2CacheSpec
mill anserL2.test.testOnly anserl2.MSHRCtlSpec
```

### Compact CHI tester foundation

Build and validate the host-side tester components before running a DUT profile:

```sh
make tester-foundation
```

This checks the independent memory model, Home model, requester, trace, directory, DataStorage, Snoop, transition, transport and related checker components. It is host/tester evidence, not DUT architectural acceptance.

### Finite DUT profiles

All finite profiles build the current RTL and native Compact CHI runner, then run seeded traces with independent checkers:

```sh
make deterministic-test
make random-read-test
make lower-snoop-test
make victim-test
make node-actions-test
make configured-node-test
make random-actions-test
```

The default seeds are controlled by `SEEDS`:

```sh
make victim-test SEEDS="42 7"
```

The input configuration can be changed with `TLTEST_INI`; the mixed-operation profile uses `RANDOM_ACTIONS_INI`:

```sh
TLTEST_INI=/path/to/cchitest.ini make configured-node-test SEEDS="42"
RANDOM_ACTIONS_INI=/path/to/random-actions.ini make random-actions-test SEEDS="42"
```

### Sustained verification

The supported pressure and endpoint verification target is:

```sh
make verification-test
```

Useful overrides are:

```sh
make verification-test \
  SEEDS="42 7" \
  STRESS_CYCLES=20000 \
  STRESS_INI=/path/to/stress.ini
```

This is a bounded supported profile. It checks real handshakes, stalls, Retry/P-Credit activity, endpoint completion, storage/resource drain and selected architectural transitions. It is not a complete formal protocol signoff.

### Direct Compact CHI build and run

After generating RTL:

```sh
make compactchi-test
```

The target builds `l2-test`'s Verilator host, runs the default Compact CHI configuration and stores evidence under `build/`. The default fixture contains one coherent L1D-like node, two transient TL-UL-like nodes representing L1I and PTW, and one MMIO node.

The lower-level commands are:

```sh
make verilog
make -C l2-test compactchi-build \
  THREADS_BUILD=4 \
  DUT_SV="$PWD/build/L2Cache.sv" \
  COMPACTCHI_OBJ_DIR="$PWD/build/compactchi-obj"
```

The native runner is then produced at the requested object directory. The exact run/check command and profile contract are documented in [l2-test/main/CompactCHI/README.md](l2-test/main/CompactCHI/README.md).

### PBOP stream qualification

The fixed PBOP stream uses the repository fixture at `src/test/config/pbop-stream.ini`:

```sh
make pbop-stream-test
```

This is a bounded physical prefetch qualification. It checks accepted training, predicted requests, terminal feedback, page-crossing suppression and resource drain. VBOP/TLB behavior is intentionally deferred.

### Global guard

```sh
make global-test
```

This target remains a rejection guard. A passing finite profile does not publish global architectural acceptance. Do not use it as the normal development test command.

## Generated outputs and cleanup

All generated RTL, Verilator objects, native binaries, traces, logs and acceptance records are placed below `build/` unless a target or environment variable supplies another path.

```sh
make clean
```

`make clean` removes the complete `build/` directory, including saved performance and acceptance evidence. Copy any evidence you need before running it. No generated output is required to compile the source again.

## Performance baseline

A single-seed sustained Compact CHI baseline is recorded in:

- [build/performance-baseline.md](build/performance-baseline.md);
- [build/performance-baseline.json](build/performance-baseline.json).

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

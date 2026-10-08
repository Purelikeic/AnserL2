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
native firtool is installed, select its **bin directory** explicitly. For example,
with the native 1.149.0 binary available in the macOS Chisel cache:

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
suite) and records the tested source
digest under `build/unit-acceptance.json`. `make test` runs the entire Mill test
target, including both top-level transaction suites, under the same exclusive
verification lock. Treadle top tests are intentionally small but can be slow.

Broader traffic uses the adapted [l2-test submodule](l2-test/main/CompactCHI/README.md)
against standalone generated SV:

```sh
make init
make global-test
make global-test SEEDS="42 7 12345 17 9999"
```

The global runner rejects missing or stale unit evidence. It checks 128 mixed
demand reads followed by MakeUnique, a dirty client Snoop return, a unique
re-acquisition and a modified WriteBackFull. Other coverage includes alias
changes, either beat order, separated responses with distinct Home and RSP
routing, early P-Credits, both E.b clean eviction completion branches, dirty
replacement, ordinary/forwarded Snoops and DCT, independent random backpressure,
50-cycle stalls, and Flush cancellation/restart. Every 256-bit beat, response
DBID, downstream CompAck and transaction release is tracked. Generated SV,
logs and simulator objects stay under ignored `build/`. The new Compact CHI
frontend preserves the tester's existing TileLink targets and does not add a
simulator-library dependency to the cache RTL.

ECC is deferred and is not an acceptance gate. Non-ECC CHI error encoding and
propagation follow CoupledL2 as a reference convention; the supplied Compact
CHI draft leaves its RespErr section unspecified. MMIO uses an explicit
AllowRetry=0 contract and supports split read completion and both downstream
write completion forms.

The default storage configuration follows the design documents: 128 sets, 4 ways, 64-byte lines, two 32-byte beats, 16 MSHRs, and 8 WriteBackBuffer reservation entries.

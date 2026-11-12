# AnserL2

A standalone Chisel L2 cache with **Compact CHI upstream** and **AMBA CHI E.b
downstream**, without Rocket-Chip or Diplomacy dependencies.

Default configuration: 1 MiB, four slices, eight ways, 64-byte lines and 16 MSHRs
per slice. Includes DRRIP replacement, physical best-offset prefetching (PBOP),
Retry/P-Credit handling and a multi-entry MMIO bridge.

## Build and test

Run from the repository root. RTL uses Mill, a JDK, Scala 2.13.15, Chisel 6.7.0
and firtool; native tests additionally need Verilator, a C++20 compiler, Python 3,
SQLite3 and zlib development libraries. Set `CHISEL_FIRTOOL_PATH` to the directory
containing a compatible native `firtool` if needed.

```sh
git submodule update --init l2-test
make compile
make verilog                  # SystemVerilog under build/
make unit-fast                # Daily module tests
make test-integration         # Top-level protocol loops
make unit                     # Complete ChiselTest regression
make test-chiseldb             # Real RTL → DPI → SQLite integration
make native-test NATIVE_OUTPUT="$PWD/build/native-run-01"
make pbop-ablation PBOP_OUTPUT="$PWD/build/pbop-pair-01" # Synthetic on/off study
```

Native acceptance uses the independent `../CHIron` checkout for physical CHI
transaction auditing (`CHIRON_ROOT` can be overridden in `l2-test`). Each native
run requires a **new output directory**. See the [tester guide](l2-test/main/CompactCHI/README.md)
for profiles, configuration and checker boundaries.

## Status and scope

The local baseline passes ChiselTest and six bounded native profiles with
independent data/coherence/resource checks and ChiselDB/VCD alignment. This is
not full protocol signoff or Core/DiffTest acceptance. General same-line/flush
race interleavings and workload performance qualification remain open; synthetic
traffic results are not Core IPC measurements.

Atomic/AMO, WriteUnique, virtual-address prefetching, storage ECC, DFT and MBIST
are outside the current scope. CHI DataCheck, Poison and RespErr remain supported
transport mechanisms.

## Source and documentation

- `src/main/scala/anserl2/`: cache RTL; `compactchi/` and `chi/` hold protocol types.
- `src/test/`: ChiselTest, native harness and finite acceptance runners.
- `l2-test/`: native stimulus and independent checkers.
- [Design documents](../docs/l2cache/index.md) live in the separate sibling repository.

Generated RTL, binaries, SQLite databases, waveforms and verification records
belong under ignored `build/`. **`make clean` deletes that directory, including
saved experimental evidence.**

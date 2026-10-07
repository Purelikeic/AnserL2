# AnserL2
Open-source L2 (RN) cache for open-source RISC-V core. Supports CHI Issue B/C/E.b protocols.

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

The default storage configuration follows the design documents: 128 sets, 4 ways, 64-byte lines, two 32-byte beats, 16 MSHRs, and 8 WriteBackBuffer reservation entries.

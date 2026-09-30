# AnserL2
Open-source L2 (RN) cache for open-source RISC-V core. Supports CHI Issue B/C/E.b protocols.

## Build

This repository uses standalone Chisel modules and does not depend on Rocket-Chip or Diplomacy.

```sh
mill anserL2.compile
mill anserL2.test.test
```

The default storage configuration follows the design documents: 128 sets, 4 ways, 64-byte lines, two 32-byte beats, 16 MSHRs, and 8 WriteBackBuffer reservation entries.

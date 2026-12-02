# AnserL2

AnserL2 is an ECOS Team project: a standalone Chisel L2 cache with Compact CHI upstream and AMBA CHI E.b downstream.
The default configuration is 1 MiB: four slices, eight ways, 64-byte lines and 16 MSHRs per slice.

## Build and test

From the repository root, with a JDK, Mill and firtool installed:

```sh
make verilog          # Generate build/L2Cache.sv
make unit-fast        # Run selected ChiselTest suites
make test-integration # Run top-level integration tests
```

For native verification, run `make init` and follow the [tester guide](l2-test/main/CompactCHI/README.md).
`make clean` removes `build/`, including saved experiment results.

License: [Mulan PSL v2](LICENSE).

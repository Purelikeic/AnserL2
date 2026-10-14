# Compact CHI test architecture

The default AnserL2 test fixture is [cchitest.ini](../l2-test/main/CompactCHI/config/cchitest.ini). It keeps the existing TL-Test INI section names because the tester parser is shared, but the file belongs to the Compact CHI frontend and is tracked with it.

The default topology models one CPU core and four upstream node identities:

| Node identity | Tester port | Protocol role | Legal default traffic |
| --- | --- | --- | --- |
| node 0 | TL-C slot 0 | L1D | coherent ReadShared/ReadUnique and control actions in applicable profiles |
| node 1 | TL-UL slot 0 | L1I | non-coherent ReadOnce only |
| node 2 | TL-UL slot 1 | PTW | non-coherent ReadOnce only |
| node 3 | MMIO slot 0 | MMIO | ReadNoSnp and WriteNoSnp |

L1I and PTW share the non-coherent ReadOnce transport class. Their separate TL-UL slots preserve the four-node CPU-core topology expected by the CPL2-aligned fixture. L1D is the only persistent coherent client in the default topology, and MMIO uses the dedicated no-snoop region.

`cchitest.ini` controls the fixture through the existing `[tltest.config]`, `[tltest.fuzzer]` and `[tltest.sequence]` sections. The default sequence modes are `fuzz_stream` for all four nodes, so the default configured run exercises the L1D, L1I, PTW and MMIO identities instead of relying on an implicit tester layout.

`make test` performs the full project unit regression and then runs the default configured Compact CHI node test with seed 42. The standalone target is:

```sh
make default-node-test
```

Other targets select narrower profiles: `deterministic-test`, `random-read-test`, `lower-snoop-test`, `victim-test`, `node-actions-test`, `configured-node-test`, `random-actions-test` and `verification-test`. The formal 103-gate acceptance remains the broader supported-profile matrix; the default `make test` fixture is the short CPU-core smoke path.

The generated run directory copies the input as `cchitest.ini`. The generic TL-Test frontend still has legacy `tltest.ini` defaults for unrelated non-Compact-CHI targets; those names are separate from the tracked Compact CHI fixture.

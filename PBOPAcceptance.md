# PBOP integration acceptance

**Passed. Directed PBOP case expansion stops at this stage.**

The frozen implementation/test snapshot is parent `6e46441eadac8e048431ffb254077766c5c92feb`
and tester submodule `bff55f808bcaec0e1762e143231959783ca68671`. This closes the
physical PBOP training, issue/drop, merge and terminal-feedback boundary against
the finite checklist below. Production RTL is unchanged from the PBOP boundary
baseline `d19b24b`.

| Closing criterion | Frozen-source evidence |
| --- | --- |
| Original prefetch / merged demand survives RetryAck and matching P-Credit | `retry-original`, `retry-merge`: reissued identity and attributes retained; only AllowRetry/P-Credit changes; no reissue before matching credit; one terminal feedback and one merged-demand training; resource drain |
| Demand arrives after the first grant beat | `late`, `denied-late`: second beat paused; no early demand data/training or prefetch feedback; later cache hit, or a new acquisition after NDERR prevents installation |
| DERR data propagation and final completion | `corrupt-merge`, `corrupt-late`: only the first Home beat marks DERR; both demand beats retain DERR and expected data; stored bytes retained; ECC error=false |

These directed top tests use small teacher tables. The production 37-offset,
`badScore=1` teacher is checked by the independent limited ReadOnce stream.
Existing external/PBOP arbitration tests cover unlocked priority and retention of
a PBOP offer stalled by real Slice ingress; this arbitration matrix is not expanded.

| Frozen gate | Result |
| --- | --- |
| Unit runner / PBOP stream runner host checks | 5/5 + 5/5 |
| Focused ChiselTest | 134/134, 12 suites |
| Compile and generated-SV lint | Passed |
| Tester foundation | 22/22 targets |
| Production PBOP stream, seed42 | 1536 training; 294 issue / 294 complete; 102 page crossings suppressed; 138 delayed-training drops; 0 s3 training drops; 1536 independently checked DataStorage versions |
| Existing native profiles | 30/30 runs: deterministic-read, random-read, lower-snoop, victim, node-actions and configured; seeds 42, 7, 12345, 17, 9999 |
| Existing topology matrix | 5/5 cases, seed42: one-core-two-coherent, three-core-transient, mmio-only, stream and anvil |
| Complete `make unit` | 208/208, 38 suites; one invocation, about 23 minutes |

`make unit` is the complete module/Slice gate, including slow replacement checks.
The real `L2CacheSpec` is covered by focused. The project-level `L2CacheRandomSpec`
is outside this unit gate; this report does not claim a complete project/global
architectural acceptance.

Source/tester/runner/configuration fingerprints stayed unchanged across all 15
serial gates. The source digest is
`5916d1f839a065a5f7ac2682a168f174b9c62a9bd602dc9aaa0d70394ec05d43`;
the SV digest is
`d54c1f566b94891ccabc2e57e125807973c3e3c899f4823ba99de0b7e713bdce`.

The machine-readable record is
[build/pbop-integration-closeout-acceptance.json](build/pbop-integration-closeout-acceptance.json).
[build/pbop-closeout-6e46441/](build/pbop-closeout-6e46441/) retains each gate's
commands, logs, copied acceptance record and SHA-256 digests. Prior gate records
are archived under `prior-artifacts`; historical boundary/integration/global
aggregate fingerprints were preserved. Generated evidence stays under ignored
`build/`; this report commits the stage result and its frozen reference.

Global architectural acceptance remains guarded and was not run or published.
General training eligibility completeness is not claimed outside reset-empty,
unique first-access ReadOnce with no maintenance/errors or s3 snapshot drops.
Arbitrary Snoop/CMO/victim/Retry permutations, sustained contention and broader
topology remain later random-coherence/usage scope. VBOP waits for a real Core
TLB boundary and performance requirements; Way, ECC and Hint-guided Grant remain
deferred. Exclusive, Atomic and WriteUnique remain Illegal.

Further PBOP directed tests require a real defect and its minimal regression.
The finite integration stage is closed; continuing validation does not reopen an
unbounded corner-case series.

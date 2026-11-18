# TileLink to Compact CHI integration module

This directory contains the Core-integration-only `TlCompactChi*` requester adapter.
It is intentionally outside `src/main/scala` so the standalone AnserL2 build remains
free of Rocket-Chip/TileLink dependencies.

The XiangShan integration build must explicitly add this directory together with the
current `src/main/scala/anserl2/compactchi` protocol sources. The module handles only
cacheable requester traffic. Ordinary non-cacheable and Device traffic remains on the
native CoupledL2 MMIOBridge path and is merged at the integration RN boundary.

This is a migrated candidate, not an acceptance result. It must be revalidated against
AnserL2 `f5dbe8d` and XiangShan `7a1bbc6` before use.

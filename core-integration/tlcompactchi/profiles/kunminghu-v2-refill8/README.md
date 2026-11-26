# Kunminghu V2 eight-slot performance candidate

This profile reproduces the candidate used for the eight-slot full-line permission A/B. Use AnserL2 `2eb6dc952bd95c901aab22893aab180364d16a3e` or a checkout with the same RTL and test sources. Apply `refill8.patch` to an isolated XiangShan checkout at `23a0596b1cf931dc9d5a5137ca57e588ef291b43` and source `profile.env` before elaborating `KunminghuV2AnserL2Config` with CHI E.b.

The profile selects eight DCache refill slots and full-line permission. ICache and PTW each use four refill slots. DCache uses four Evict slots and one WriteBackFull slot. For measurement, use one core, eight Verilator model threads, serial DPI, assertions, online DiffTest and DRAMSim3.

The accepted 100k + 900k `gcc_typeck/2716` window uses 1,546,239 ROI cycles with full-line permission and 1,978,562 with the switch disabled. The matched `mcf/12253` windows both use 3,371,991 ROI cycles. The long-window sampling uses the same candidate and frozen second-round checkpoint inputs.

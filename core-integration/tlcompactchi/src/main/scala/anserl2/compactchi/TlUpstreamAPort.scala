package anserl2.compactchi

import chisel3._
import chisel3.util.Decoupled

/** Selected TileLink A-channel fields at the upstream acquire boundary.
  *
  * This is not the full TLBundleA and does not provide complete TileLink
  * compatibility. It carries only the fields that select a refill transaction;
  * mask, data, user, echo and corrupt are outside this cut and need the future
  * XiangShan shim.
  *
  * The widths follow the rocket-chip TileLink definition used by XiangShan: A
  * opcode is 4 bits and A param is 3 bits, because param is
  * max(TLAtomics.width = 3, TLPermissions.aWidth = 2, TLHints.width = 1).
  * Keeping both fields at full width lets the port validate CBO opcodes and
  * reserved param values before a truncation could alias them onto a legal
  * acquire.
  */
class TlUpstreamAReq(sourceBits: Int, addressBits: Int) extends Bundle {
  val opcode = UInt(4.W)
  val param = UInt(3.W)
  val size = UInt(3.W)
  val source = UInt(sourceBits.W)
  val address = UInt(addressBits.W)
}

/** Acquire and Get boundary from the selected TileLink A fields onto one
  * Compact CHI refill transaction.
  *
  * supported means both this boundary and the shared mapping accept the whole
  * presented message. The boundary accepts only AcquireBlock with NtoB, NtoT or
  * BtoT, AcquirePerm with NtoT or BtoT, and Get with param 0. It therefore
  * refuses AcquirePerm NtoB, every param above BtoT and every Get param but 0;
  * the acquire refusals are intentionally stricter than the provisional
  * AcquirePerm mapping in TlCompactChiMap.acquire, which lets any grow value
  * select ReadUnique. A Get maps onto the transient ReadOnce and needs no
  * CompAck. The mapping still performs the size and line-address checks, so
  * this module does not repeat them.
  *
  * An unsupported message stays ready-low and is not consumed. unsupported is
  * the combinational diagnostic for an a.valid presented in that state, not an
  * error counter. This cut holds no state: a supported a.valid keeps
  * refillReq.valid and its fields asserted until refillReq.ready, and a later
  * refillReq.ready propagates to a.ready in the same cycle.
  */
class TlUpstreamAPort(c: CompactChiParams, sourceBits: Int = 6, addressBits: Int = 48) extends Module {
  require(sourceBits >= 1)
  require(addressBits >= 6 && addressBits <= 64)

  val io = IO(new Bundle {
    val a = Flipped(Decoupled(new TlUpstreamAReq(sourceBits, addressBits)))
    val refillReq = Decoupled(new TlRefillTxnReq(sourceBits))
    /** a.valid with fields this cut cannot forward. */
    val unsupported = Output(Bool())
  })

  // refillRequest gets the full-width opcode and param. Its size and line
  // address checks are reused rather than duplicated here.
  val refill = TlCompactChiMap.refillRequest(c, io.a.bits.opcode, io.a.bits.param, io.a.bits.address.pad(64), io.a.bits.size)
  val acquireBlock = io.a.bits.opcode === TlCompactChiMap.A.AcquireBlock.U &&
    (io.a.bits.param === TlCompactChiMap.Grow.NtoB.U ||
      io.a.bits.param === TlCompactChiMap.Grow.NtoT.U ||
      io.a.bits.param === TlCompactChiMap.Grow.BtoT.U)
  val acquirePerm = io.a.bits.opcode === TlCompactChiMap.A.AcquirePerm.U &&
    (io.a.bits.param === TlCompactChiMap.Grow.NtoT.U ||
      io.a.bits.param === TlCompactChiMap.Grow.BtoT.U)
  // A Get carries no grow value; only param 0 is accepted.
  val get = io.a.bits.opcode === TlCompactChiMap.A.Get.U && io.a.bits.param === 0.U
  val supported = (acquireBlock || acquirePerm || get) && refill.supported
  val issue = io.a.valid && supported

  io.refillReq.valid := issue
  io.a.ready := io.refillReq.ready && supported
  io.unsupported := io.a.valid && !supported

  // supported implies opcode is AcquireBlock, AcquirePerm or Get and param is
  // at most BtoT (Get exactly 0), so these slices are checked values, never a
  // raw truncation.
  // The payload follows supported rather than valid: a legal message that is
  // merely idle keeps its metadata, so the real refill table can compute
  // refillReq.ready from it. An unsupported message still zeroes every field.
  io.refillReq.bits.source := Mux(supported, io.a.bits.source, 0.U)
  io.refillReq.bits.aOpcode := Mux(supported, io.a.bits.opcode(2, 0), 0.U)
  io.refillReq.bits.grow := Mux(supported, io.a.bits.param(1, 0), 0.U)
  io.refillReq.bits.addr := Mux(supported, io.a.bits.address.pad(64), 0.U)
  io.refillReq.bits.size := Mux(supported, io.a.bits.size, 0.U)
}

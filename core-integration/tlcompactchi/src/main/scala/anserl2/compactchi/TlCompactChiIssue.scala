package anserl2.compactchi

import chisel3._
import chisel3.util.Decoupled

/** TileLink A-channel fields that select one Compact CHI refill request. */
class TlCompactChiIssueReq extends Bundle {
  val aOpcode = UInt(3.W)
  val grow = UInt(2.W)
  val addr = UInt(64.W)
  val size = UInt(3.W)
}

/** Compact CHI request fields issued for one supported TileLink refill. */
class TlCompactChiIssueOut(c: CompactChiParams) extends Bundle {
  val opcode = UInt(c.reqOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
  val size = UInt(c.sizeBits.W)
}

/** Issues one Compact CHI refill request per supported TileLink AcquireBlock.
  *
  * refillRequest checks the whole message, so an unsupported message neither
  * becomes valid nor accepts the input. No state is held: a message is only
  * accepted when the downstream can take the request in the same cycle.
  */
class TlCompactChiIssue(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlCompactChiIssueReq))
    val out = Decoupled(new TlCompactChiIssueOut(c))
  })

  val refill = TlCompactChiMap.refillRequest(c, io.in.bits.aOpcode, io.in.bits.grow, io.in.bits.addr, io.in.bits.size)
  io.out.valid := io.in.valid && refill.supported
  io.in.ready := io.out.ready && refill.supported
  // refillRequest already zeroes opcode, addr and size when it is Unsupported.
  io.out.bits.opcode := refill.opcode
  io.out.bits.addr := refill.addr
  io.out.bits.size := refill.size
}

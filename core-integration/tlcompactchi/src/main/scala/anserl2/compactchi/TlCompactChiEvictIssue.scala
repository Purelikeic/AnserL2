package anserl2.compactchi

import chisel3._
import chisel3.util.Decoupled

/** TileLink C-channel fields that select one Compact CHI clean evict. */
class TlCompactChiEvictIssueReq extends Bundle {
  val cOpcode = UInt(3.W)
  val addr = UInt(64.W)
}

/** Compact CHI event fields issued for one supported clean evict. */
class TlCompactChiEvictIssueOut(c: CompactChiParams) extends Bundle {
  val opcode = UInt(c.evtOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
}

/** Issues one Compact CHI Evict per supported TileLink Release.
  *
  * evictRequest checks the whole message, so an unsupported message neither
  * becomes valid nor accepts the input. No state is held: a message is only
  * accepted when the downstream can take the event in the same cycle.
  */
class TlCompactChiEvictIssue(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlCompactChiEvictIssueReq))
    val out = Decoupled(new TlCompactChiEvictIssueOut(c))
  })

  val evict = TlCompactChiMap.evictRequest(c, io.in.bits.cOpcode, io.in.bits.addr)
  io.out.valid := io.in.valid && evict.supported
  io.in.ready := io.out.ready && evict.supported
  // evictRequest already zeroes opcode and addr when it is Unsupported.
  io.out.bits.opcode := evict.opcode
  io.out.bits.addr := evict.addr
}

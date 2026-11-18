package anserl2.compactchi

import chisel3._
import chisel3.util.Decoupled

/** Downstream DAT fields that select one TileLink GrantData beat. */
class TlCompactChiGrantIssueReq(c: CompactChiParams) extends Bundle {
  val datOpcode = UInt(c.upDatOpcodeBits.W)
  val resp = UInt(c.respBits.W)
  /** Wider than the Compact CHI DataID so a too-large value is not truncated
    * into the field; the DataID check rejects it instead.
    */
  val dataId = UInt((c.dataIdBits + 1).W)
  val data = UInt(c.dataBits.W)
}

/** TileLink D-channel GrantData fields issued for one supported DAT beat. */
class TlCompactChiGrantIssueOut(c: CompactChiParams) extends Bundle {
  val opcode = UInt(TlCompactChiMap.D.opcodeBits.W)
  val param = UInt(TlCompactChiMap.D.paramBits.W)
  val dataId = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
}

/** Issues one TileLink GrantData per supported downstream Compact CHI DAT beat.
  *
  * refillBeat checks the opcode, cap and DataID together, so an unsupported
  * beat neither becomes valid nor accepts the input. No state is held: a beat
  * is only accepted when the downstream can take it in the same cycle, and the
  * input data is then passed through unchanged.
  */
class TlCompactChiGrantIssue(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlCompactChiGrantIssueReq(c)))
    val out = Decoupled(new TlCompactChiGrantIssueOut(c))
  })

  val beat = TlCompactChiMap.refillBeat(c, io.in.bits.datOpcode, io.in.bits.resp, io.in.bits.dataId)
  io.out.valid := io.in.valid && beat.supported
  io.in.ready := io.out.ready && beat.supported
  // refillBeat already zeroes opcode, param and dataId when it is Unsupported.
  io.out.bits.opcode := beat.opcode
  io.out.bits.param := beat.param
  io.out.bits.dataId := beat.dataId
  io.out.bits.data := Mux(beat.supported, io.in.bits.data, 0.U)
}

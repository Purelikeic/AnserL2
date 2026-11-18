package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Mux1H, Valid}

/** TileLink E-channel fields that select one upstream Compact CHI CompAck.
  *
  * The sink is the requester scoreboard index allocated by TlRefillTxn. It is
  * not the DBID.
  */
class TlRefillCompAckReq(c: CompactChiParams) extends Bundle {
  val eOpcode = UInt(3.W)
  val sink = UInt(c.txnIdBits.W)
}

/** Upstream Compact CHI CompAck issued for one GrantAck. */
class TlRefillCompAckOut(c: CompactChiParams) extends Bundle {
  val opcode = UInt(c.upRspOpcodeBits.W)
  /** Completer DBID stored for the refill, not the TileLink sink. */
  val txnID = UInt(c.dbidBits.W)
}

/** Issues one upstream CompAck per supported TileLink GrantAck of a tracked
  * refill.
  *
  * grantAck maps the E-channel opcode and the DBID kept for the sink selected
  * by TlRefillTxn. The entry must be occupied and its DBID captured, so a
  * GrantAck without a stored DBID is refused rather than sent without one. No
  * state is held: this module neither clears the entry nor frees the scoreboard
  * slot; free reports the CompAck handshake for the caller to free.
  */
class TlRefillCompAck(c: CompactChiParams, entries: Int = 4, sourceBits: Int = 16) extends Module {
  require(entries >= 1 && entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlRefillCompAckReq(c)))
    val entry = Input(Vec(entries, new TlRefillTxnEntry(c, sourceBits)))
    val dbid = Input(Vec(entries, Valid(UInt(c.dbidBits.W))))
    val out = Decoupled(new TlRefillCompAckOut(c))
    val free = Output(Valid(UInt(c.txnIdBits.W)))
  })

  val sinkLegal = io.in.bits.sink < entries.U
  // A one-hot match avoids an out-of-range Vec index, which is undefined, and
  // keeps an illegal sink from aliasing any entry. No match selects no entry.
  val sinkMatch = VecInit((0 until entries).map(i => io.in.bits.sink === i.U))
  val selectedEntryValid = Mux1H(sinkMatch.zip(io.entry.map(_.valid)))
  val selectedDbidValid = Mux1H(sinkMatch.zip(io.dbid.map(_.valid)))
  val selectedDbid = Mux1H(sinkMatch.zip(io.dbid.map(_.bits)))
  val ack = TlCompactChiMap.grantAck(c, io.in.bits.eOpcode, selectedDbid)
  val hit = sinkLegal && selectedEntryValid && selectedDbidValid
  // ready does not depend on in.valid, matching the other issuers.
  val canAck = ack.supported && hit

  io.out.valid := io.in.valid && canAck
  io.in.ready := io.out.ready && canAck
  io.out.bits.opcode := Mux(canAck, ack.opcode, 0.U)
  io.out.bits.txnID := Mux(canAck, ack.txnID, 0.U)

  // The caller frees the scoreboard slot only once the CompAck is accepted.
  io.free.valid := io.in.fire
  io.free.bits := Mux(io.in.fire, io.in.bits.sink, 0.U)
}

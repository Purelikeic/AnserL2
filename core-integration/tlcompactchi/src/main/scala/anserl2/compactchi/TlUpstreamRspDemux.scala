package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Mux1H}

/** Compact CHI downstream RSP fields that the demultiplexer routes by txnID.
  *
  * These are the fields the child requests need: refill takes all four, evict
  * only the opcode and txnID, and writeback the opcode, txnID and DBID. Nothing
  * here stores a response and no field is interpreted.
  */
class TlCompactChiRsp(c: CompactChiParams) extends Bundle {
  val rspOpcode = UInt(c.downRspOpcodeBits.W)
  val txnID = UInt(c.txnIdBits.W)
  val dbid = UInt(c.dbidBits.W)
  val resp = UInt(c.respBits.W)
}

/** Routes one downstream Compact CHI Rsp to the child that owns its txnID.
  *
  * The ranges come from the transaction ID layout: 0 until refillEntries
  * belongs to the refill scoreboard, idBase until writeBase to the evict
  * scoreboard, and writeBase alone to the writeback path. Every other txnID
  * matches no range, so no output becomes valid and in.ready stays low; an
  * unsupported response is refused instead of being consumed or aliased onto a
  * supported one.
  *
  * Routing compares ID ranges instead of indexing a Vec, so an out-of-range
  * txnID cannot wrap onto a valid entry. At most one range matches, so the
  * selected output's ready is the input ready and no output arbitration is
  * needed. The opcode is not inspected and no state is held: fields are
  * forwarded, and every output is held at zero unless it is the selected output
  * of a valid response.
  */
class TlUpstreamRspDemux(
  c: CompactChiParams,
  refillEntries: Int = 4,
  evictEntries: Int = 4,
  idBase: Int = 4,
  writeBase: Int = 8
) extends Module {
  require(refillEntries >= 1 && evictEntries >= 1)
  require(idBase >= refillEntries, "the evict range must not start inside the refill range")
  require(writeBase == idBase + evictEntries, "the writeback ID must directly follow the evict range")
  require(writeBase + 1 <= (1 << c.txnIdBits), "the writeback ID must fit the txnID width")

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlCompactChiRsp(c)))
    val refill = Decoupled(new TlRefillCompGrantReq(c))
    val evict = Decoupled(new TlEvictAckReq(c))
    val writeback = Decoupled(new TlWriteBackRspReq(c))
  })

  val isRefill = io.in.bits.txnID < refillEntries.U
  val isEvict = io.in.bits.txnID >= idBase.U && io.in.bits.txnID < writeBase.U
  val isWriteback = io.in.bits.txnID === writeBase.U

  io.refill.valid := io.in.valid && isRefill
  io.evict.valid := io.in.valid && isEvict
  io.writeback.valid := io.in.valid && isWriteback

  // At most one range matches, so only its ready reaches the input; an
  // unsupported txnID matches no range and keeps in.ready low.
  io.in.ready := Mux1H(
    Seq(
      isRefill -> io.refill.ready,
      isEvict -> io.evict.ready,
      isWriteback -> io.writeback.ready
    )
  )

  io.refill.bits.rspOpcode := Mux(io.refill.valid, io.in.bits.rspOpcode, 0.U)
  io.refill.bits.txnID := Mux(io.refill.valid, io.in.bits.txnID, 0.U)
  io.refill.bits.dbid := Mux(io.refill.valid, io.in.bits.dbid, 0.U)
  io.refill.bits.resp := Mux(io.refill.valid, io.in.bits.resp, 0.U)

  io.evict.bits.rspOpcode := Mux(io.evict.valid, io.in.bits.rspOpcode, 0.U)
  io.evict.bits.txnID := Mux(io.evict.valid, io.in.bits.txnID, 0.U)

  // TlWriteBackRspReq carries no resp field, so it has no destination here.
  io.writeback.bits.rspOpcode := Mux(io.writeback.valid, io.in.bits.rspOpcode, 0.U)
  io.writeback.bits.txnID := Mux(io.writeback.valid, io.in.bits.txnID, 0.U)
  io.writeback.bits.dbid := Mux(io.writeback.valid, io.in.bits.dbid, 0.U)
}

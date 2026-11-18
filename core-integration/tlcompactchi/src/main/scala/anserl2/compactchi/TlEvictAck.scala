package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Mux1H, Valid}

/** Compact CHI downstream RSP fields that select one TileLink ReleaseAck.
  *
  * Only the RSP opcode and txnID select the evict table entry; DBID, address
  * and sink are not part of the acknowledgement.
  */
class TlEvictAckReq(c: CompactChiParams) extends Bundle {
  val rspOpcode = UInt(c.downRspOpcodeBits.W)
  val txnID = UInt(c.txnIdBits.W)
}

/** TileLink D-channel ReleaseAck issued for one completed Compact CHI Evict. */
class TlEvictAckOut(sourceBits: Int) extends Bundle {
  val opcode = UInt(TlCompactChiMap.D.opcodeBits.W)
  val source = UInt(sourceBits.W)
}

/** Returns the TileLink source kept for a completed clean evict.
  *
  * A downstream Rsp Comp names the Compact CHI txnID of the Evict, so slot i
  * carries the CHI txnID idBase + i. The slot is selected by a one-hot compare
  * against that ID; an out-of-range txnID, including a refill ID below idBase,
  * matches no slot instead of aliasing slot 0. The entry must be valid, which
  * also rejects a Comp for an Evict that was never issued.
  *
  * The entry table is an input and this module must not write it. No state is
  * held: free reports the ReleaseAck handshake for the caller to clear the
  * entry and release the txnID.
  */
class TlEvictAck(c: CompactChiParams, entries: Int = 4, idBase: Int = 4, sourceBits: Int = 16) extends Module {
  require(entries >= 1 && idBase >= 0)
  require(idBase + entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlEvictAckReq(c)))
    val entry = Input(Vec(entries, new TlEvictTxnEntry(c, sourceBits)))
    val out = Decoupled(new TlEvictAckOut(sourceBits))
    val free = Output(Valid(UInt(c.txnIdBits.W)))
  })

  val inRange = io.in.bits.txnID >= idBase.U && io.in.bits.txnID < (idBase + entries).U
  // A one-hot match avoids an out-of-range Vec index, which is undefined, and
  // keeps an illegal txnID from aliasing any entry. No match selects no entry.
  val txnMatch = VecInit((0 until entries).map(i => io.in.bits.txnID === (idBase + i).U))
  val selectedValid = Mux1H(txnMatch.zip(io.entry.map(_.valid)))
  val selectedSource = Mux1H(txnMatch.zip(io.entry.map(_.source)))
  val hit = inRange && selectedValid
  val canAck = io.in.bits.rspOpcode === CompactChiOpcode.Rsp.Comp && hit

  // ready does not depend on in.valid, matching the other issuers.
  io.out.valid := io.in.valid && canAck
  io.in.ready := io.out.ready && canAck
  io.out.bits.opcode := Mux(canAck, TlCompactChiMap.D.ReleaseAck.U, 0.U)
  io.out.bits.source := Mux(canAck, selectedSource, 0.U)

  // The caller clears the entry and releases the txnID only once the
  // ReleaseAck is accepted.
  io.free.valid := io.in.fire
  io.free.bits := Mux(io.in.fire, io.in.bits.txnID, 0.U)
}

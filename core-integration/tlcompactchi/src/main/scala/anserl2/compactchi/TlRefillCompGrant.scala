package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Mux1H, Valid}

/** Downstream Compact CHI RSP fields that select one TileLink Grant for a
  * tracked refill.
  *
  * The txnID names the refill scoreboard slot allocated by TlRefillTxn. The
  * DBID is passed through to capture so the caller can keep it with that slot;
  * this module does not store it.
  */
class TlRefillCompGrantReq(c: CompactChiParams) extends Bundle {
  val rspOpcode = UInt(c.downRspOpcodeBits.W)
  val txnID = UInt(c.txnIdBits.W)
  val dbid = UInt(c.dbidBits.W)
  val resp = UInt(c.respBits.W)
}

/** TileLink D-channel Grant issued for a clean Compact CHI Comp response. */
class TlRefillCompGrantOut(c: CompactChiParams, sourceBits: Int) extends Bundle {
  val opcode = UInt(TlCompactChiMap.D.opcodeBits.W)
  val param = UInt(TlCompactChiMap.D.paramBits.W)
  /** TileLink source stored with this transaction; independent of the CHI SrcID. */
  val source = UInt(sourceBits.W)
  /** TlRefillTxn scoreboard slot of the txnID, not the DBID. */
  val sink = UInt(c.txnIdBits.W)
  /** Stored Compact CHI size of the refill; the 64-byte line size here. */
  val size = UInt(c.sizeBits.W)
}

/** Returns one TileLink Grant for a clean refill Comp instead of GrantData.
  *
  * Only a downstream Rsp Comp whose clean Resp gives a Grant cap is supported,
  * so a dirty or I Resp and every non-Comp Rsp opcode are refused. The txnID
  * selects a refill scoreboard entry by a one-hot compare; an out-of-range
  * txnID, including one in the evict range, matches no entry instead of
  * aliasing entry 0, and the entry must be valid. An entry issued ReadOnce is
  * refused as well: a transient Get completes on data and must never receive a
  * dataless Grant.
  *
  * The entry table is an input and this module must not write it. No state is
  * held: capture reports the DBID of the accepted Comp for the caller to store,
  * and this module does not free the entry.
  */
class TlRefillCompGrant(c: CompactChiParams, entries: Int = 4, sourceBits: Int = 16) extends Module {
  require(entries >= 1 && entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlRefillCompGrantReq(c)))
    val entry = Input(Vec(entries, new TlRefillTxnEntry(c, sourceBits)))
    val out = Decoupled(new TlRefillCompGrantOut(c, sourceBits))
    val capture = Output(Valid(new TlRefillTxnDbid(c)))
  })

  val cap = TlCompactChiMap.grantCap(c, io.in.bits.resp)
  val inRange = io.in.bits.txnID < entries.U
  // A one-hot match avoids an out-of-range Vec index, which is undefined, and
  // keeps an illegal txnID from aliasing entry 0. No match selects no entry.
  val txnMatch = VecInit((0 until entries).map(i => io.in.bits.txnID === i.U))
  val selectedValid = Mux1H(txnMatch.zip(io.entry.map(_.valid)))
  val selectedSource = Mux1H(txnMatch.zip(io.entry.map(_.source)))
  val selectedSize = Mux1H(txnMatch.zip(io.entry.map(_.size)))
  val selectedOpcode = Mux1H(txnMatch.zip(io.entry.map(_.opcode)))
  val hit = inRange && selectedValid
  // MakeUnique grants writable permission to the full-line store.
  val capMatches = cap.supported && (selectedOpcode =/= CompactChiOpcode.Req.MakeUnique ||
    cap.param === TlCompactChiMap.Cap.toT.U)
  // A ReadOnce Get is transient and must return data, never a dataless Grant.
  val canGrant = io.in.bits.rspOpcode === CompactChiOpcode.Rsp.Comp && hit && capMatches &&
    selectedOpcode =/= CompactChiOpcode.Req.ReadOnce

  // ready does not depend on in.valid, matching the other issuers.
  io.out.valid := io.in.valid && canGrant
  io.in.ready := io.out.ready && canGrant
  io.out.bits.opcode := Mux(canGrant, TlCompactChiMap.D.Grant.U, 0.U)
  io.out.bits.param := Mux(canGrant, cap.param, 0.U)
  io.out.bits.source := Mux(canGrant, selectedSource, 0.U)
  io.out.bits.sink := Mux(canGrant, io.in.bits.txnID, 0.U)
  io.out.bits.size := Mux(canGrant, selectedSize, 0.U)

  io.capture.valid := io.in.fire
  io.capture.bits.txnID := Mux(io.in.fire, io.in.bits.txnID, 0.U)
  io.capture.bits.dbid := Mux(io.in.fire, io.in.bits.dbid, 0.U)
}

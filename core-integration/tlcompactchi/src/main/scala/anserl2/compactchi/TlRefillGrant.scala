package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Mux1H}

/** Downstream DAT fields that select one TileLink GrantData beat for a refill
  * transaction.
  *
  * The TxnID is the requester scoreboard index allocated by TlRefillTxn. It is
  * not the DBID.
  */
class TlRefillGrantReq(c: CompactChiParams) extends Bundle {
  val datOpcode = UInt(c.upDatOpcodeBits.W)
  val resp = UInt(c.respBits.W)
  /** Wider than the Compact CHI DataID so a too-large value is not truncated
    * into the field; the DataID check rejects it instead.
    */
  val dataId = UInt((c.dataIdBits + 1).W)
  val data = UInt(c.dataBits.W)
  val txnID = UInt(c.txnIdBits.W)
  /** Carried for the bridge to capture on an accepted beat. GrantData never
    * reads it, so it decides neither canGrant nor any output.
    */
  val dbid = UInt(c.dbidBits.W)
}

/** TileLink D-channel data fields issued for one refill beat.
  *
  * opcode is GrantData for an Acquire and AccessAckData for a transient Get.
  */
class TlRefillGrantOut(c: CompactChiParams, sourceBits: Int) extends Bundle {
  val opcode = UInt(TlCompactChiMap.D.opcodeBits.W)
  val param = UInt(TlCompactChiMap.D.paramBits.W)
  val dataId = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
  /** TileLink source stored with this transaction; independent of the CHI SrcID. */
  val source = UInt(sourceBits.W)
  /** TlRefillTxn scoreboard index of the TxnID, not the DBID. */
  val sink = UInt(c.txnIdBits.W)
  /** Stored Compact CHI size of the refill; the 64-byte line size here. */
  val size = UInt(c.sizeBits.W)
}

/** Issues one TileLink data response per supported refill beat of a tracked
  * transaction.
  *
  * The issued opcode stored in the selected entry chooses the response. An
  * Acquire entry keeps the GrantData and clean-cap check in refillBeat. A
  * ReadOnce entry is a transient Get: it accepts CompData with Resp I or UC
  * only and returns AccessAckData with param 0, so a Get is never mapped to a
  * Grant. The caller's entry table supplies the TileLink source and size for
  * the TxnID. No state is held: the same valid entry may be read for every
  * DataID of a line, and this module neither clears the entry nor frees the
  * scoreboard slot.
  */
class TlRefillGrant(c: CompactChiParams, entries: Int = 4, sourceBits: Int = 16) extends Module {
  require(entries >= 1 && entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlRefillGrantReq(c)))
    val entry = Input(Vec(entries, new TlRefillTxnEntry(c, sourceBits)))
    val out = Decoupled(new TlRefillGrantOut(c, sourceBits))
  })

  val beat = TlCompactChiMap.refillBeat(c, io.in.bits.datOpcode, io.in.bits.resp, io.in.bits.dataId)
  // ReadOnce cannot use refillBeat's DataID output: an I Resp makes that
  // combined mapping Unsupported, so its fields are zero. The standalone DataID
  // check keeps the real beat index for the Get path.
  val dataIdResult = TlCompactChiMap.dataId(c, io.in.bits.dataId)
  val txnIdLegal = io.in.bits.txnID < entries.U
  // A one-hot match avoids an out-of-range Vec index, which is undefined, and
  // keeps an illegal TxnID from aliasing any entry. No match selects no source.
  val entryMatch = VecInit((0 until entries).map(i => io.in.bits.txnID === i.U))
  val hit = txnIdLegal && (entryMatch.asUInt & VecInit(io.entry.map(_.valid)).asUInt).orR
  val selectedSource = Mux1H(entryMatch.zip(io.entry.map(_.source)))
  val selectedSize = Mux1H(entryMatch.zip(io.entry.map(_.size)))
  val selectedOpcode = Mux1H(entryMatch.zip(io.entry.map(_.opcode)))
  // A Get entry holds the issued ReadOnce opcode. Its line is a transient read
  // with no retained permission, so only Resp I and UC are legal and the beat
  // becomes AccessAckData. An Acquire entry keeps the GrantData and clean-cap
  // check in refillBeat.
  val readOnce = selectedOpcode === CompactChiOpcode.Req.ReadOnce
  val readOnceBeat = io.in.bits.datOpcode === CompactChiOpcode.Dat.CompData &&
    (io.in.bits.resp === TlCompactChiMap.Resp.I.U || io.in.bits.resp === TlCompactChiMap.Resp.UC.U) &&
    dataIdResult.supported
  // ready does not depend on in.valid, matching the other issuers.
  val canGrant = hit && selectedOpcode =/= CompactChiOpcode.Req.MakeUnique &&
    Mux(readOnce, readOnceBeat, beat.supported)

  io.out.valid := io.in.valid && canGrant
  io.in.ready := io.out.ready && canGrant
  io.out.bits.opcode := Mux(canGrant, Mux(readOnce, TlCompactChiMap.D.AccessAckData.U, beat.opcode), 0.U)
  io.out.bits.param := Mux(canGrant, Mux(readOnce, 0.U, beat.param), 0.U)
  io.out.bits.dataId := Mux(canGrant, Mux(readOnce, dataIdResult.dataId, beat.dataId), 0.U)
  io.out.bits.data := Mux(canGrant, io.in.bits.data, 0.U)
  io.out.bits.source := Mux(canGrant, selectedSource, 0.U)
  io.out.bits.sink := Mux(canGrant, io.in.bits.txnID, 0.U)
  io.out.bits.size := Mux(canGrant, selectedSize, 0.U)
}

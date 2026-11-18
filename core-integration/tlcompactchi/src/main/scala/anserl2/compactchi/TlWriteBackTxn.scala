package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, PriorityEncoder, Valid}

/** TileLink C-channel fields that select one Compact CHI WriteBackFull. */
class TlWriteBackTxnReq(sourceBits: Int) extends Bundle {
  /** TileLink source stored with this transaction; independent of the CHI SrcID. */
  val source = UInt(sourceBits.W)
  val cOpcode = UInt(3.W)
  val addr = UInt(64.W)
}

/** Compact CHI event fields issued for one supported dirty release. */
class TlWriteBackTxnOut(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val opcode = UInt(c.evtOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
}

/** One entry of the writeback transaction table.
  *
  * It keeps the TileLink source needed to route the release together with the
  * Compact CHI WriteBackFull that was issued.
  */
class TlWriteBackTxnEntry(c: CompactChiParams, sourceBits: Int) extends Bundle {
  val valid = Bool()
  val source = UInt(sourceBits.W)
  val opcode = UInt(c.evtOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
}

/** Tracks the Compact CHI WriteBackFull transactions issued for TileLink ReleaseData.
  *
  * A message is supported only when cOpcode is ReleaseData, the release check
  * accepts it and the line address is legal. release provides the
  * WriteBackFull opcode and lineAddr provides the checked address; release
  * without data stays out of this table. An unsupported message neither
  * becomes valid nor accepts the input. A supported message takes the lowest
  * free entry in the same cycle that the downstream accepts it. A local slot i
  * carries the CHI txnID writeBase + i, so the refill scoreboard's IDs below
  * writeBase stay out of this table. free names a CHI txnID and releases an
  * entry in the same cycle, so that slot can be allocated immediately; an
  * allocation then wins over the free of the same entry.
  */
class TlWriteBackTxn(c: CompactChiParams, entries: Int = 4, writeBase: Int = 8, sourceBits: Int = 16) extends Module {
  require(entries >= 1 && writeBase >= 0)
  require(writeBase + entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlWriteBackTxnReq(sourceBits)))
    val out = Decoupled(new TlWriteBackTxnOut(c))
    val free = Input(Valid(UInt(c.txnIdBits.W)))
    val entry = Output(Vec(entries, new TlWriteBackTxnEntry(c, sourceBits)))
  })

  val table = RegInit(VecInit(Seq.fill(entries)(0.U.asTypeOf(new TlWriteBackTxnEntry(c, sourceBits)))))
  val release = TlCompactChiMap.release(c, io.in.bits.cOpcode)
  val line = TlCompactChiMap.lineAddr(c, io.in.bits.addr)

  // ReleaseData carries the line, so only it selects this table; a Release
  // without data and a misaligned line are not supported here.
  val supported = io.in.bits.cOpcode === TlCompactChiMap.C.ReleaseData.U && release.supported && line.supported

  // free names an entry only when its CHI txnID lies in [writeBase, writeBase + entries).
  val freeLegal = io.free.valid && io.free.bits >= writeBase.U && io.free.bits < (writeBase + entries).U
  val available = VecInit((0 until entries).map(i => !table(i).valid || (freeLegal && io.free.bits === (writeBase + i).U)))
  val hasAvailable = available.asUInt.orR
  val allocSlot = PriorityEncoder(available)
  val allocTxnID = writeBase.U + allocSlot

  val issuable = io.in.valid && supported && hasAvailable
  io.out.valid := issuable
  io.in.ready := io.out.ready && supported && hasAvailable
  io.out.bits.txnID := Mux(issuable, allocTxnID, 0.U)
  io.out.bits.opcode := Mux(issuable, release.opcode, 0.U)
  io.out.bits.addr := Mux(issuable, line.addr, 0.U)

  for (i <- 0 until entries) {
    val freeHere = freeLegal && io.free.bits === (writeBase + i).U && table(i).valid
    val allocHere = io.in.fire && allocSlot === i.U
    when(freeHere) {
      table(i).valid := false.B
    }
    // Written after the free so an allocation to the freed slot wins.
    when(allocHere) {
      table(i).valid := true.B
      table(i).source := io.in.bits.source
      table(i).opcode := release.opcode
      table(i).addr := line.addr
    }
  }

  io.entry := table
}

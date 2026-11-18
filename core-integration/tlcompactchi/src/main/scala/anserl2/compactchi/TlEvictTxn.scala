package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, PriorityEncoder, Valid}

/** TileLink C-channel fields that select one Compact CHI clean evict. */
class TlEvictTxnReq(sourceBits: Int) extends Bundle {
  /** TileLink source stored with this transaction; independent of the CHI SrcID. */
  val source = UInt(sourceBits.W)
  val cOpcode = UInt(3.W)
  val addr = UInt(64.W)
}

/** Compact CHI event fields issued for one supported clean evict. */
class TlEvictTxnOut(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val opcode = UInt(c.evtOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
}

/** One entry of the evict transaction table.
  *
  * It keeps the TileLink source needed to route the release together with the
  * Compact CHI Evict that was issued.
  */
class TlEvictTxnEntry(c: CompactChiParams, sourceBits: Int) extends Bundle {
  val valid = Bool()
  val source = UInt(sourceBits.W)
  val opcode = UInt(c.evtOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
}

/** Tracks the Compact CHI Evict transactions issued for TileLink Release.
  *
  * evictRequest checks the whole message, so an unsupported message neither
  * becomes valid nor accepts the input. A supported message takes the lowest
  * free entry in the same cycle that the downstream accepts it. A local slot i
  * carries the CHI txnID idBase + i, so the refill scoreboard's IDs below
  * idBase stay out of this table. free names a CHI txnID and releases an entry
  * in the same cycle, so that slot can be allocated immediately; an allocation
  * then wins over the free of the same entry.
  */
class TlEvictTxn(c: CompactChiParams, entries: Int = 4, idBase: Int = 4, sourceBits: Int = 16) extends Module {
  require(entries >= 1 && idBase >= 0)
  require(idBase + entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlEvictTxnReq(sourceBits)))
    val out = Decoupled(new TlEvictTxnOut(c))
    val free = Input(Valid(UInt(c.txnIdBits.W)))
    val entry = Output(Vec(entries, new TlEvictTxnEntry(c, sourceBits)))
  })

  val table = RegInit(VecInit(Seq.fill(entries)(0.U.asTypeOf(new TlEvictTxnEntry(c, sourceBits)))))
  val evict = TlCompactChiMap.evictRequest(c, io.in.bits.cOpcode, io.in.bits.addr)

  // free names an entry only when its CHI txnID lies in [idBase, idBase + entries).
  val freeLegal = io.free.valid && io.free.bits >= idBase.U && io.free.bits < (idBase + entries).U
  val available = VecInit((0 until entries).map(i => !table(i).valid || (freeLegal && io.free.bits === (idBase + i).U)))
  val hasAvailable = available.asUInt.orR
  val allocSlot = PriorityEncoder(available)
  val allocTxnID = idBase.U + allocSlot

  val issuable = io.in.valid && evict.supported && hasAvailable
  io.out.valid := issuable
  io.in.ready := io.out.ready && evict.supported && hasAvailable
  io.out.bits.txnID := Mux(issuable, allocTxnID, 0.U)
  io.out.bits.opcode := Mux(issuable, evict.opcode, 0.U)
  io.out.bits.addr := Mux(issuable, evict.addr, 0.U)

  for (i <- 0 until entries) {
    val freeHere = freeLegal && io.free.bits === (idBase + i).U && table(i).valid
    val allocHere = io.in.fire && allocSlot === i.U
    when(freeHere) {
      table(i).valid := false.B
    }
    // Written after the free so an allocation to the freed slot wins.
    when(allocHere) {
      table(i).valid := true.B
      table(i).source := io.in.bits.source
      table(i).opcode := evict.opcode
      table(i).addr := evict.addr
    }
  }

  io.entry := table
}

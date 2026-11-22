package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, PriorityEncoder, Valid}

/** TileLink A-channel fields that select one Compact CHI refill transaction. */
class TlRefillTxnReq(sourceBits: Int) extends Bundle {
  /** TileLink source stored with this transaction; independent of the CHI SrcID. */
  val source = UInt(sourceBits.W)
  val aOpcode = UInt(3.W)
  val grow = UInt(2.W)
  val addr = UInt(64.W)
  val size = UInt(3.W)
}

/** Compact CHI request fields issued for one supported refill transaction. */
class TlRefillTxnOut(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val opcode = UInt(c.reqOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
  val size = UInt(c.sizeBits.W)
}

/** Compact CHI DBID observed for one refill transaction. */
class TlRefillTxnDbid(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val dbid = UInt(c.dbidBits.W)
}

/** One entry of the refill transaction table.
  *
  * It keeps the TileLink source needed to route the response together with the
  * Compact CHI request that was issued.
  */
class TlRefillTxnEntry(c: CompactChiParams, sourceBits: Int) extends Bundle {
  val valid = Bool()
  val source = UInt(sourceBits.W)
  val opcode = UInt(c.reqOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
  val size = UInt(c.sizeBits.W)
}

/** Tracks the Compact CHI refill transactions issued for TileLink AcquireBlock.
  *
  * refillRequest checks the whole message, so an unsupported message neither
  * becomes valid nor accepts the input. A supported message takes the lowest
  * free entry in the same cycle that the downstream accepts it. free releases
  * an entry in the same cycle, so that slot can be allocated immediately; an
  * allocation then wins over the free of the same entry.
  *
  * The DBID is kept in registers separate from the entry table. The first DBID
  * captured for an occupied entry stays; later captures do not replace it. The
  * entry's current valid bit gates a capture, so an allocation takes effect for
  * capture only from the next cycle. A free, including one that shares an
  * allocation, clears the entry's DBID.
  */
class TlRefillTxn(c: CompactChiParams, entries: Int = 4, sourceBits: Int = 16,
  fullLineAcquirePerm: Boolean = false) extends Module {
  require(entries >= 1 && entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlRefillTxnReq(sourceBits)))
    val out = Decoupled(new TlRefillTxnOut(c))
    val free = Input(Valid(UInt(c.txnIdBits.W)))
    val capture = Input(Valid(new TlRefillTxnDbid(c)))
    val entry = Output(Vec(entries, new TlRefillTxnEntry(c, sourceBits)))
    val dbid = Output(Vec(entries, Valid(UInt(c.dbidBits.W))))
  })

  val table = RegInit(VecInit(Seq.fill(entries)(0.U.asTypeOf(new TlRefillTxnEntry(c, sourceBits)))))
  val dbids = RegInit(VecInit(Seq.fill(entries)(0.U.asTypeOf(Valid(UInt(c.dbidBits.W))))))
  val refill = TlCompactChiMap.refillRequest(c, io.in.bits.aOpcode, io.in.bits.grow, io.in.bits.addr, io.in.bits.size)

  val issuedOpcode = Mux(fullLineAcquirePerm.B && io.in.bits.aOpcode === TlCompactChiMap.A.AcquirePerm.U,
    CompactChiOpcode.Req.MakeUnique, refill.opcode)

  // free is ignored unless it names an entry that exists and is occupied.
  val freeLegal = io.free.valid && io.free.bits < entries.U
  val available = VecInit((0 until entries).map(i => !table(i).valid || (freeLegal && io.free.bits === i.U)))
  val hasAvailable = available.asUInt.orR
  val allocId = PriorityEncoder(available)

  val issuable = io.in.valid && refill.supported && hasAvailable
  io.out.valid := issuable
  io.in.ready := io.out.ready && refill.supported && hasAvailable
  io.out.bits.txnID := Mux(issuable, allocId, 0.U)
  io.out.bits.opcode := Mux(issuable, issuedOpcode, 0.U)
  io.out.bits.addr := Mux(issuable, refill.addr, 0.U)
  io.out.bits.size := Mux(issuable, refill.size, 0.U)

  // An out-of-range capture matches no entry, so it cannot alias entry 0.
  val captureLegal = io.capture.valid && io.capture.bits.txnID < entries.U

  for (i <- 0 until entries) {
    val freeHere = freeLegal && io.free.bits === i.U && table(i).valid
    val allocHere = io.in.fire && allocId === i.U
    when(freeHere) {
      table(i).valid := false.B
    }
    // Written after the free so an allocation to the freed slot wins.
    when(allocHere) {
      table(i).valid := true.B
      table(i).source := io.in.bits.source
      table(i).opcode := issuedOpcode
      table(i).addr := refill.addr
      table(i).size := refill.size
    }

    // free and allocation clear the DBID and also beat a capture of the same
    // entry; an allocation is visible to capture only from the next cycle.
    when(freeHere || allocHere) {
      dbids(i) := 0.U.asTypeOf(Valid(UInt(c.dbidBits.W)))
    }.elsewhen(captureLegal && io.capture.bits.txnID === i.U && table(i).valid && !dbids(i).valid) {
      dbids(i).valid := true.B
      dbids(i).bits := io.capture.bits.dbid
    }
  }

  io.entry := table
  io.dbid := dbids
}

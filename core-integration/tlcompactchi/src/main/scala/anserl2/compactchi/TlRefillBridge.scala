package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Mux1H, PriorityEncoder}

/** Joins the refill transaction table, the GrantData return, the dataless
  * Grant return and the CompAck into one refill scoreboard.
  *
  * The transaction table owns the entries and the DBID registers. The Grant and
  * CompAck children read them through txn.io.entry and txn.io.dbid. An Acquire
  * entry is released only by an accepted CompAck, and that free reaches the
  * table in the same cycle so a waiting request can reuse the slot. A Get entry
  * is a transient ReadOnce: it returns its line as AccessAckData beats through
  * the D bank and needs neither a DBID nor a CompAck, so it is released once
  * both DataID beats have been accepted into that bank. The bank, not this
  * scoreboard, then owns the stored source and data.
  *
  * The DBID rides on the CompData beat or on the dataless Comp and is stored
  * only when that response is accepted, so a refused or stalled response stores
  * nothing and neither response frees an Acquire entry. A ReadOnce entry never
  * captures a DBID. The scoreboard has one capture port, so an accepted
  * CompData beat holds the Comp input low and the Comp request waits for the
  * next cycle.
  *
  * There is one free port. An accepted CompAck has priority; a completed Get
  * keeps its registered per-slot DataID mask and retires on a later cycle. A
  * same-cycle allocation clears the mask of the slot it reuses.
  */
class TlRefillBridge(c: CompactChiParams, entries: Int = 4, sourceBits: Int = 16,
  fullLineAcquirePerm: Boolean = false) extends Module {
  require(entries >= 1 && entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new TlRefillTxnReq(sourceBits)))
    val chi = Decoupled(new TlRefillTxnOut(c))
    val dat = Flipped(Decoupled(new TlRefillGrantReq(c)))
    val grantOut = Decoupled(new TlRefillGrantOut(c, sourceBits))
    val rsp = Flipped(Decoupled(new TlRefillCompGrantReq(c)))
    /** Dataless TileLink Grant; grantOut is the refill data return. */
    val grant = Decoupled(new TlRefillCompGrantOut(c, sourceBits))
    val ackIn = Flipped(Decoupled(new TlRefillCompAckReq(c)))
    val compAck = Decoupled(new TlRefillCompAckOut(c))
  })

  val txn = Module(new TlRefillTxn(c, entries, sourceBits, fullLineAcquirePerm))
  val grant = Module(new TlRefillGrant(c, entries, sourceBits))
  val comp = Module(new TlRefillCompGrant(c, entries, sourceBits))
  val ack = Module(new TlRefillCompAck(c, entries, sourceBits))

  // The issued opcode stored with the entry is the only Get/Acquire
  // discriminator; there is no second kind table. An out-of-range txnID matches
  // no entry and is therefore never ReadOnce.
  val entryReadOnce = VecInit(txn.io.entry.map(_.opcode === CompactChiOpcode.Req.ReadOnce))
  private def issuedReadOnce(txnID: UInt): Bool =
    Mux1H(VecInit((0 until entries).map(i => txnID === i.U)).zip(entryReadOnce))

  txn.io.in <> io.req
  io.chi <> txn.io.out

  grant.io.in <> io.dat
  grant.io.entry := txn.io.entry
  io.grantOut <> grant.io.out

  // The scoreboard has one capture port, so a CompData beat and a dataless
  // Comp must not both report a DBID in the same cycle. While the data beat is
  // accepted the Comp input is held low: comp does not fire, its Grant valid
  // and rsp.ready stay low, and the Comp request stays pending. Otherwise rsp
  // and grant couple straight through to comp.
  comp.io.entry := txn.io.entry
  val datFires = grant.io.in.fire
  comp.io.in.valid := io.rsp.valid && !datFires
  comp.io.in.bits := io.rsp.bits
  io.rsp.ready := comp.io.in.ready && !datFires
  io.grant <> comp.io.out

  // A ReadOnce Get needs no DBID: it completes on data and never sends a
  // CompAck, so a stored or stray DBID can neither free it nor trigger an E.
  val captureData = datFires && !issuedReadOnce(io.dat.bits.txnID)
  val compFires = comp.io.in.fire
  txn.io.capture.valid := captureData || compFires
  txn.io.capture.bits.txnID :=
    Mux(captureData, io.dat.bits.txnID, Mux(compFires, comp.io.capture.bits.txnID, 0.U))
  txn.io.capture.bits.dbid :=
    Mux(captureData, io.dat.bits.dbid, Mux(compFires, comp.io.capture.bits.dbid, 0.U))

  ack.io.in <> io.ackIn
  ack.io.entry := txn.io.entry
  ack.io.dbid := txn.io.dbid
  io.compAck <> ack.io.out

  // One bit per DataID records the beats accepted into the D bank for a
  // ReadOnce slot. Only grantOut.fire is an acceptance, so a refused,
  // duplicate, unsupported or foreign-ID beat never marks the mask. Both
  // registered bits make the slot retireable, one cycle after the bank took
  // the last beat.
  val beatMaskBits = 1 << c.dataIdBits
  val readOnceBeats = RegInit(VecInit(Seq.fill(entries)(0.U(beatMaskBits.W))))
  val allReadOnceBeats = ((1 << beatMaskBits) - 1).U
  val retireMatch = VecInit((0 until entries).map(i => readOnceBeats(i) === allReadOnceBeats))
  val retireValid = retireMatch.asUInt.orR
  val retireId =
    if (entries == 1) 0.U(c.txnIdBits.W)
    else PriorityEncoder(retireMatch).pad(c.txnIdBits)

  // The accepted CompAck keeps the single free port for the coherent Acquire
  // completion. A completed Get retires from its retained mask on a later
  // cycle, so both completions survive when they meet in the same cycle.
  val retireFire = retireValid && !ack.io.free.valid
  txn.io.free.valid := ack.io.free.valid || retireFire
  txn.io.free.bits := Mux(ack.io.free.valid, ack.io.free.bits, retireId)

  for (i <- 0 until entries) {
    val allocHere = txn.io.in.fire && txn.io.out.bits.txnID === i.U
    val beatHere = io.grantOut.fire && io.grantOut.bits.sink === i.U && entryReadOnce(i)
    // A new allocation clears any mask left by the previous occupant and wins
    // over a free or a beat of the same slot in the same cycle.
    when(allocHere) {
      readOnceBeats(i) := 0.U
    }.elsewhen(retireFire && retireId === i.U) {
      readOnceBeats(i) := 0.U
    }.elsewhen(beatHere) {
      readOnceBeats(i) := readOnceBeats(i) | (1.U << io.grantOut.bits.dataId)
    }
  }
}

package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, log2Ceil}

/** Joins one WriteBackFull request, its response permission and its buffered
  * CopyBackWrData beats.
  *
  * The txn table owns the single entry at CHI txnID writeBase and the data
  * module owns the permission and the beats. The entry valid bit is a register,
  * so a response or a data beat arriving in the same cycle as the ReleaseData
  * handshake is refused; both become acceptable one clock later. A response is
  * taken only when its txnID is writeBase, so another transaction's response
  * never grants this writeback even when its opcode is legal. While no entry is
  * allocated, the data module inputs stay shut so a stray response or beat
  * cannot be captured for a future writeback.
  *
  * rsp.ready is canTake or canDrop, so it names this writeback alone and does
  * not depend on rsp.valid. An unallocated entry drops a writeBase response so
  * it cannot hold the shared RSP port. The permit sees an opcode only on a
  * taken rsp.fire cycle; a foreign txnID, a dropped response, the done cycle
  * and the delayed clear cycle neither sample an opcode nor record a DBID.
  *
  * sent counts accepted datOut handshakes. It is a register, so the done cycle
  * follows the last beat: the buffer lowers out.valid while clear is high, and
  * clearing in the last handshake cycle would swallow that beat. done is the
  * full beat count plus the permit's maySendData and hasComp, so a Comp alone or
  * every beat without Comp never raises releaseAck.
  *
  * While done and the entry is allocated, releaseAck offers the stored TileLink
  * source with opcode ReleaseAck and the entry stays allocated. A low
  * releaseAck.ready holds that offer: nothing is cleared, freed, or accepted
  * from req or rsp. The accepted ack clears the data module and frees the CHI
  * txnID writeBase one cycle later, not in the handshake cycle, because the core
  * observes the ack only after that edge; the freed entry is reusable in the
  * clear cycle itself.
  *
  * The CHI txnID writeBase names the request alone. Every CopyBackWrData beat
  * carries the DBID of the response that permitted data, passed to the data
  * module on the accepted rsp handshake, and the delayed clear drops that DBID
  * together with the permission so a later writeback cannot reuse it.
  */
class TlWriteBackOne(c: CompactChiParams, writeBase: Int = 8, sourceBits: Int = 16) extends Module {
  require(writeBase >= 0 && writeBase + 1 <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new TlWriteBackTxnReq(sourceBits)))
    val chi = Decoupled(new TlWriteBackTxnOut(c))
    val rsp = Flipped(Decoupled(new TlWriteBackRspReq(c)))
    val datIn = Flipped(Decoupled(new TlCopyBackBufIn(c)))
    val datOut = Decoupled(new TlCopyBackBufOut(c))
    /** TileLink ReleaseAck for the stored ReleaseData source. */
    val releaseAck = Decoupled(new TlEvictAckOut(sourceBits))
  })

  val txn = Module(new TlWriteBackTxn(c, entries = 1, writeBase = writeBase, sourceBits = sourceBits))
  val data = Module(new TlWriteBackData(c))

  val beats = 512 / c.dataBits
  val sent = RegInit(0.U(log2Ceil(beats + 1).W))

  txn.io.in <> io.req
  io.chi <> txn.io.out

  // The single entry register owns the writeback. Its output gates every data
  // module input, so neither a beat nor a response is captured while no
  // WriteBackFull is allocated.
  val allocated = txn.io.entry(0).valid
  val done = sent === beats.U && data.io.maySendData && data.io.hasComp

  // The ack waits in the allocated entry until the core takes it. The entry
  // keeps both done and the stored source high, so a low ready holds the offer.
  io.releaseAck.valid := done && allocated
  io.releaseAck.bits.opcode := Mux(done && allocated, TlCompactChiMap.D.ReleaseAck.U, 0.U)
  io.releaseAck.bits.source := Mux(done && allocated, txn.io.entry(0).source, 0.U)

  // An accepted ack clears the data module and frees the entry on the next
  // cycle, so the core has observed the ack before writeBase may be reused.
  val clear = RegInit(false.B)
  clear := io.releaseAck.fire

  // Only the writeback's own CHI txnID may answer it, and ready does not wait
  // for rsp.valid. A done writeback and the delayed clear both refuse a new
  // response. An unallocated entry drops a writeBase response so a stray one
  // cannot hold the shared RSP port, and a dropped response reaches neither
  // the permit, the Comp bit nor the DBID register.
  val owned = io.rsp.bits.txnID === writeBase.U
  val canTake = owned && allocated && !done && !clear
  val canDrop = owned && !allocated && !clear
  io.rsp.ready := canTake || canDrop
  data.io.rsp.valid := io.rsp.fire && canTake
  data.io.rsp.bits := io.rsp.bits.rspOpcode
  data.io.rspDbid := io.rsp.bits.dbid
  data.io.clear := clear

  data.io.in.valid := io.datIn.valid && allocated
  io.datIn.ready := data.io.in.ready && allocated
  data.io.in.bits := io.datIn.bits
  io.datOut <> data.io.out

  // The delayed clear frees writeBase; a waiting ReleaseData allocating into
  // the same cycle wins in the txn table.
  txn.io.free.valid := clear
  txn.io.free.bits := writeBase.U

  // The ack handshake resets the sent count so the entry cannot acknowledge
  // twice while the data module is only cleared on the next cycle.
  sent := Mux(io.releaseAck.fire, 0.U, Mux(io.datOut.fire, sent + 1.U, sent))
}

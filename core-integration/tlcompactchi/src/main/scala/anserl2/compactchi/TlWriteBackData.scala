package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Valid}

/** Joins the WriteBackFull permission and its buffered CopyBackWrData beats.
  *
  * The permit remembers the response permissions and the buffer holds the
  * beats. Both see the same clear, so dropping one writeback discards its
  * permission and its data together. The permission outputs are the permit
  * registers and the beat outputs are the buffer registers, so each updates
  * one clock after its input.
  *
  * The DBID register sits beside the permit and keeps the data buffer ID the
  * beats must carry. Only a response that permits data, a DBIDResp or a
  * CompDBIDResp, records it, so a Comp records nothing even when it carries a
  * DBID. The first recorded DBID stays and a later data-permitting response
  * does not replace it. clear drops it, and a data-permitting response in the
  * same cycle starts a new transaction with that response's DBID alone. The
  * same accepted response updates the permit and this register, so the DBID
  * becomes visible on the same clock as maySendData.
  */
class TlWriteBackData(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val rsp = Input(Valid(UInt(c.downRspOpcodeBits.W)))
    /** DBID of the response on rsp; read only when rsp.valid is high. */
    val rspDbid = Input(UInt(c.dbidBits.W))
    val clear = Input(Bool())
    val in = Flipped(Decoupled(new TlCopyBackBufIn(c)))
    val maySendData = Output(Bool())
    val hasComp = Output(Bool())
    val out = Decoupled(new TlCopyBackBufOut(c))
  })

  val permit = Module(new TlWriteBackPermit(c))
  val buf = Module(new TlCopyBackBuf(c))

  // The same opcode classification the permit uses names the responses that
  // permit data, so a Comp never records a DBID.
  val classifier = Module(new TlWriteBackRsp(c))
  classifier.io.rspOpcode := io.rsp.bits
  val recordsDbid = io.rsp.valid && classifier.io.maySendData

  val dbidRecorded = RegInit(false.B)
  val dbid = RegInit(0.U(c.dbidBits.W))
  when(io.clear) {
    dbidRecorded := recordsDbid
    dbid := Mux(recordsDbid, io.rspDbid, 0.U)
  }.elsewhen(recordsDbid && !dbidRecorded) {
    dbidRecorded := true.B
    dbid := io.rspDbid
  }

  permit.io.rsp := io.rsp
  permit.io.clear := io.clear

  buf.io.in <> io.in
  buf.io.maySendData := permit.io.maySendData
  buf.io.clear := io.clear
  buf.io.dbid := dbid
  buf.io.out <> io.out

  io.maySendData := permit.io.maySendData
  io.hasComp := permit.io.hasComp
}

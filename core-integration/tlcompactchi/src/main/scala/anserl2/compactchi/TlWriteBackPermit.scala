package anserl2.compactchi

import chisel3._
import chisel3.util.Valid

/** Remembers the CopyBackWrData permission carried by WriteBackFull responses.
  *
  * TlWriteBackRsp classifies the RSP opcode of this cycle. A supported response
  * ORs its maySendData and hasComp bits into the two registers, so a Comp can
  * be followed by a DBIDResp, or the reverse, before the writeback sends data.
  * An unsupported opcode, including 0 and 4, changes neither register even when
  * rsp.valid is high.
  *
  * clear drops the old writeback. A supported response in the same cycle starts
  * a new transaction, so the registers take that response alone instead of
  * OR-ing into the old permissions. The registers are the outputs, so a
  * response becomes visible one clock later. No data, DBID, CompAck, or other
  * state is kept here.
  */
class TlWriteBackPermit(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val rsp = Input(Valid(UInt(c.downRspOpcodeBits.W)))
    val clear = Input(Bool())
    val maySendData = Output(Bool())
    val hasComp = Output(Bool())
  })

  val classifier = Module(new TlWriteBackRsp(c))
  classifier.io.rspOpcode := io.rsp.bits

  val accepted = io.rsp.valid && classifier.io.supported
  val setMaySendData = accepted && classifier.io.maySendData
  val setHasComp = accepted && classifier.io.hasComp

  val maySendDataReg = RegInit(false.B)
  val hasCompReg = RegInit(false.B)
  maySendDataReg := Mux(io.clear, setMaySendData, maySendDataReg || setMaySendData)
  hasCompReg := Mux(io.clear, setHasComp, hasCompReg || setHasComp)

  io.maySendData := maySendDataReg
  io.hasComp := hasCompReg
}

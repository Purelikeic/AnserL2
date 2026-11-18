package anserl2.compactchi

import chisel3._

/** Compact CHI downstream RSP fields that complete one WriteBackFull.
  *
  * The txnID names the writeback transaction the response belongs to, so a
  * response carrying another transaction's ID grants nothing on this path. The
  * DBID is kept for later use and is not consumed here.
  */
class TlWriteBackRspReq(c: CompactChiParams) extends Bundle {
  val rspOpcode = UInt(c.downRspOpcodeBits.W)
  val txnID = UInt(c.txnIdBits.W)
  val dbid = UInt(c.dbidBits.W)
}

/** Classifies one Compact CHI downstream RSP opcode on the WriteBackFull path.
  *
  * CopyBackWrData may be sent only after a CompDBIDResp, or only after a
  * DBIDResp. A Comp on its own acknowledges the writeback but never releases
  * the line, so it sets hasComp without maySendData. This module holds no
  * state: it reports the permission carried by the opcode in this cycle and
  * has no memory of an earlier DBIDResp.
  */
class TlWriteBackRsp(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val rspOpcode = Input(UInt(c.downRspOpcodeBits.W))
    val supported = Output(Bool())
    val maySendData = Output(Bool())
    val hasComp = Output(Bool())
  })

  val isComp = io.rspOpcode === CompactChiOpcode.Rsp.Comp
  val isDBIDResp = io.rspOpcode === CompactChiOpcode.Rsp.DBIDResp
  val isCompDBIDResp = io.rspOpcode === CompactChiOpcode.Rsp.CompDBIDResp

  io.supported := isComp || isDBIDResp || isCompDBIDResp
  io.maySendData := isDBIDResp || isCompDBIDResp
  io.hasComp := isComp || isCompDBIDResp
}

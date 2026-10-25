package anserl2

import chisel3._
import chisel3.util._

object ChiDataIntegrity {
  def oddParity(data: UInt, bytes: Int): UInt =
    VecInit((0 until bytes).map(i => data(8 * (i + 1) - 1, 8 * i).xorR ^ true.B)).asUInt
  def checkError(data: UInt, check: UInt, bytes: Int): Bool =
    oddParity(data, bytes) =/= check
}

class CHITXDATFlit(d: ChiParams) extends Bundle {
  val txnID = UInt(d.txnIdBits.W)
  val srcID = UInt(d.nodeIdBits.W)
  val tgtID = UInt(d.nodeIdBits.W)
  val opcode = UInt(d.datOpcodeBits.W)
  val dbID = UInt(d.dbidBits.W)
  val homeNID = UInt(d.nodeIdBits.W)
  val respErr = UInt(d.respErrBits.W)
  val resp = UInt(d.respBits.W)
  val fwdState = UInt(d.respBits.W)
  val ccID = UInt(2.W)
  val traceTag = Bool()
  val dataCheck = UInt(d.dataCheckBits.W)
  val poison = UInt(d.poisonBits.W)
  val dataID = UInt(d.dataIdBits.W)
  val data = UInt(d.dataBits.W)
  val byteEnable = UInt(d.byteEnableBits.W)
}

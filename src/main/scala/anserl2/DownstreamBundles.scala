package anserl2

import chisel3._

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
  val dataID = UInt(d.dataIdBits.W)
  val data = UInt(d.dataBits.W)
  val byteEnable = UInt(d.byteEnableBits.W)
}

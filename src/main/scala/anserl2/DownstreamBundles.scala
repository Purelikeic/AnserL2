package anserl2

import chisel3._

class CHITXDATFlit(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val tgtID = UInt(c.downstreamNodeIdBits.W)
  val opcode = UInt(c.downDatOpcodeBits.W)
  val dbID = UInt(c.dbidBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
  val dataID = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
}

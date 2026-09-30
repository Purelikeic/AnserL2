package anserl2

import chisel3._

class CCHICompAck(c: CompactChiParams) extends Bundle {
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val txnID = UInt(c.dbidBits.W)
}

class CCHISnoopResp(c: CompactChiParams) extends Bundle {
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val txnID = UInt(c.dbidBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
}

class CCHIDataResp(c: CompactChiParams) extends Bundle {
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val txnID = UInt(c.dbidBits.W)
  val opcode = UInt(c.upDatOpcodeBits.W)
  val dataID = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
}

class CHIDownstreamResp(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val srcID = UInt(c.downstreamNodeIdBits.W)
  val tgtID = UInt(c.upstreamNodeIdBits.W)
  val opcode = UInt(c.downRspOpcodeBits.W)
  val dbID = UInt(c.dbidBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
  val cBusy = UInt(c.cBusyBits.W)
}

class CHIDownstreamData(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val srcID = UInt(c.downstreamNodeIdBits.W)
  val tgtID = UInt(c.upstreamNodeIdBits.W)
  val opcode = UInt(c.downDatOpcodeBits.W)
  val dbID = UInt(c.dbidBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
  val dataID = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
}

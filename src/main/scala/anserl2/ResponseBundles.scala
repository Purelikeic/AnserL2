package anserl2

import chisel3._

class CCHICompAck(c: CompactChiParams) extends Bundle {
  val traceTag = Bool()
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val txnID = UInt(c.dbidBits.W)
}

class CCHISnoopResp(c: CompactChiParams) extends Bundle {
  val traceTag = Bool()
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val txnID = UInt(c.dbidBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
}

class CCHIDataResp(c: CompactChiParams) extends Bundle {
  val traceTag = Bool()
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val txnID = UInt(c.dbidBits.W)
  val opcode = UInt(c.upDatOpcodeBits.W)
  val dataID = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
}

class CHIDownstreamResp(d: ChiParams) extends Bundle {
  val txnID = UInt(d.txnIdBits.W)
  val srcID = UInt(d.nodeIdBits.W)
  val tgtID = UInt(d.nodeIdBits.W)
  val opcode = UInt(d.rspOpcodeBits.W)
  val dbID = UInt(d.dbidBits.W)
  val respErr = UInt(d.respErrBits.W)
  val resp = UInt(d.respBits.W)
  val pCrdType = UInt(4.W)
  val cBusy = UInt(3.W)
  val traceTag = Bool()
}

class CHIDownstreamData(d: ChiParams) extends Bundle {
  val txnID = UInt(d.txnIdBits.W)
  val srcID = UInt(d.nodeIdBits.W)
  val tgtID = UInt(d.nodeIdBits.W)
  val opcode = UInt(d.datOpcodeBits.W)
  val dbID = UInt(d.dbidBits.W)
  val homeNID = UInt(d.nodeIdBits.W)
  val respErr = UInt(d.respErrBits.W)
  val resp = UInt(d.respBits.W)
  val dataID = UInt(d.dataIdBits.W)
  val data = UInt(d.dataBits.W)
  val traceTag = Bool()
  val dataCheck = UInt(d.dataCheckBits.W)
  val poison = UInt(d.poisonBits.W)
}

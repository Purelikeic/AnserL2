package anserl2

import anserl2.compactchi._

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

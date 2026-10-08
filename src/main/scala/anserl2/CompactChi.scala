package anserl2

import chisel3._
import chisel3.util.log2Ceil

/** Widths taken from Compact CHI 0828 section 9.1 and the CPL2 defaults. */
final case class CompactChiParams(
  addrBits: Int = 48,
  upstreamNodeIdBits: Int = 7,
  downstreamNodeIdBits: Int = 7,
  txnIdBits: Int = 8,
  dbidBits: Int = 8,
  tagAliasBits: Int = 1,
  dataBits: Int = 256,
  dataIdBits: Int = 1,
  downReqOpcodeBits: Int = 7,
  reqOpcodeBits: Int = 6,
  evtOpcodeBits: Int = 1,
  snpOpcodeBits: Int = 2,
  upRspOpcodeBits: Int = 1,
  downRspOpcodeBits: Int = 3,
  upDatOpcodeBits: Int = 2,
  downDatOpcodeBits: Int = 1,
  sizeBits: Int = 3,
  respErrBits: Int = 2,
  respBits: Int = 3,
  cBusyBits: Int = 3,
  dataSourceBits: Int = 5
) {
  require(dataBits == 64 || dataBits == 128 || dataBits == 256 || dataBits == 512)
  require(dataBits % 8 == 0)
  require(dataIdBits == log2Ceil(512 / dataBits), "Compact CHI DataID width is log2(512 / Data_Width)")
  val byteEnableBits: Int = dataBits / 8
  val dataBytes: Int = dataBits / 8
  val snoopAddrBits: Int = addrBits - 3
}

final case class ChiParams(
  addrBits: Int = 48,
  nodeIdBits: Int = 11,
  txnIdBits: Int = 12,
  dbidBits: Int = 12,
  dataBits: Int = 256,
  dataIdBits: Int = 2,
  reqOpcodeBits: Int = 7,
  rspOpcodeBits: Int = 5,
  datOpcodeBits: Int = 4,
  snpOpcodeBits: Int = 5,
  respErrBits: Int = 2,
  respBits: Int = 3
) {
  require(dataBits == 64 || dataBits == 128 || dataBits == 256 || dataBits == 512)
  val snoopAddrBits: Int = addrBits - 3
  val byteEnableBits: Int = dataBits / 8
}

object CompactChiRespErr {
  val NoError = 0.U(2.W)
  val NDERR = 3.U(2.W)
  val DERR = 2.U(2.W)
}

object ChiRespErr {
  val NoError = 0.U(2.W)
  val EXOK = 1.U(2.W)
  val DERR = 2.U(2.W)
  val NDERR = 3.U(2.W)
}

object DownstreamOpcode {
  val ReadNoSnp = 0x04.U(7.W)
  val ReadUnique = 0x07.U(7.W)
  val MakeUnique = 0x0c.U(7.W)
  val Evict = 0x0d.U(7.W)
  val WriteBackFull = 0x1b.U(7.W)
  val WriteCleanFull = 0x17.U(7.W)
  val WriteEvictOrEvict = 0x42.U(7.W)
  val WriteNoSnpPtl = 0x1c.U(7.W)
  val WriteNoSnpFull = 0x1d.U(7.W)
  val ReadNotSharedDirty = 0x26.U(7.W)
  val MakeInvalid = 0x0f.U(7.W)
  val CleanShared = 0x10.U(7.W)
  val CleanInvalid = 0x11.U(7.W)

  def isRelease(opcode: UInt): Bool = opcode === Evict || opcode === WriteBackFull ||
    opcode === WriteCleanFull || opcode === WriteEvictOrEvict
}

object DownstreamResponseOpcode {
  val SnpResp = 0x01.U(5.W)
  val CompAck = 0x02.U(5.W)
  val RetryAck = 0x03.U(5.W)
  val Comp = 0x04.U(5.W)
  val CompDBIDResp = 0x05.U(5.W)
  val DBIDResp = 0x06.U(5.W)
  val PCrdGrant = 0x07.U(5.W)
  val SnpRespFwded = 0x09.U(5.W)
  // Completion half of a separated response on the RSP channel (CPL2 chi
  // opcode table, issue-C encoding).
  val RespSepData = 0x0B.U(5.W)
}

object DownstreamDataOpcode {
  val SnpRespData = 0x01.U(4.W)
  val CopyBackWrData = 0x02.U(4.W)
  val NonCopyBackWrData = 0x03.U(4.W)
  val SnpRespDataFwded = 0x06.U(4.W)
  val CompData = 0x04.U(4.W)
  // Data half of a separated response on the DAT channel (CPL2 chi opcode
  // table, issue-C encoding).
  val DataSepResp = 0x0B.U(4.W)
}

object DownstreamSnoopOpcode {
  val SnpShared = 0x01.U(5.W)
  val SnpClean = 0x02.U(5.W)
  val SnpOnce = 0x03.U(5.W)
  val SnpNotSharedDirty = 0x04.U(5.W)
  val SnpUniqueStash = 0x05.U(5.W)
  val SnpMakeInvalidStash = 0x06.U(5.W)
  val SnpUnique = 0x07.U(5.W)
  val SnpCleanShared = 0x08.U(5.W)
  val SnpCleanInvalid = 0x09.U(5.W)
  val SnpMakeInvalid = 0x0a.U(5.W)
  val SnpStashUnique = 0x0b.U(5.W)
  val SnpStashShared = 0x0c.U(5.W)
  val SnpQuery = 0x10.U(5.W)
  val SnpSharedFwd = 0x11.U(5.W)
  val SnpCleanFwd = 0x12.U(5.W)
  val SnpOnceFwd = 0x13.U(5.W)
  val SnpNotSharedDirtyFwd = 0x14.U(5.W)
  val SnpPreferUnique = 0x15.U(5.W)
  val SnpPreferUniqueFwd = 0x16.U(5.W)
  val SnpUniqueFwd = 0x17.U(5.W)
}

object CompactChiOpcode {
  object Evt {
    val Evict = 0.U(1.W)
    val WriteBackFull = 1.U(1.W)
  }
  object Req {
    val StashShared = 0x00.U(6.W)
    val StashUnique = 0x01.U(6.W)
    val ReadNoSnp = 0x02.U(6.W)
    val ReadOnce = 0x03.U(6.W)
    val ReadShared = 0x04.U(6.W)
    val WriteNoSnpPtl = 0x08.U(6.W)
    val WriteNoSnpFull = 0x09.U(6.W)
    val CleanShared = 0x0c.U(6.W)
    val CleanInvalid = 0x0d.U(6.W)
    val MakeInvalid = 0x0e.U(6.W)
    val ReadUnique = 0x10.U(6.W)
    val MakeUnique = 0x12.U(6.W)
  }
  object Snp {
    val SnpMakeInvalid = 0.U(2.W)
    val SnpToInvalid = 1.U(2.W)
    val SnpToShared = 2.U(2.W)
    val SnpToClean = 3.U(2.W)
  }
  object Rsp {
    val CompStash = 0.U(3.W)
    val Comp = 1.U(3.W)
    val DBIDResp = 2.U(3.W)
    val CompDBIDResp = 3.U(3.W)
    val CompCMO = 4.U(3.W)
    val CompAck = 0.U(1.W)
    val SnpResp = 1.U(1.W)
  }
  object Dat {
    val CompData = 0.U(1.W)
    val NonCopyBackWrData = 0.U(2.W)
    val CopyBackWrData = 2.U(2.W)
    val SnpRespData = 3.U(2.W)
  }
}

class CCHIREQ(c: CompactChiParams, cache: CacheParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val tgtID = UInt(c.downstreamNodeIdBits.W)
  val opcode = UInt(c.reqOpcodeBits.W)
  val size = UInt(c.sizeBits.W)
  val addr = UInt(c.addrBits.W)
  val tagAlias = UInt(c.tagAliasBits.W)
  val ns = Bool()
  val order = UInt(2.W)
  val memAttr = UInt(4.W)
  val excl = Bool()
  val expCompData = Bool()
  val expCompStash = Bool()
  val wayValid = Bool()
  val way = UInt(cache.wayBits.W)
  val traceTag = Bool()
}

class CCHIEVT(c: CompactChiParams, cache: CacheParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val tgtID = UInt(c.downstreamNodeIdBits.W)
  val opcode = UInt(c.evtOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
  val ns = Bool()
  val memAttr = Bool()
  val wayValid = Bool()
  val way = UInt(cache.wayBits.W)
  val traceTag = Bool()
}

class CCHIRXRSPFlit(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.dbidBits.W)
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val tgtID = UInt(c.downstreamNodeIdBits.W)
  val opcode = UInt(c.upRspOpcodeBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
  val traceTag = Bool()
}

class CCHIRXDATFlit(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.dbidBits.W)
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val tgtID = UInt(c.downstreamNodeIdBits.W)
  val opcode = UInt(c.upDatOpcodeBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
  val dataID = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
  val byteEnable = UInt(c.byteEnableBits.W)
  val traceTag = Bool()
}

class CCHITXRSPFlit(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.dbidBits.W)
  val srcID = UInt(c.downstreamNodeIdBits.W)
  val tgtID = UInt(c.upstreamNodeIdBits.W)
  val opcode = UInt(c.downRspOpcodeBits.W)
  val dbID = UInt(c.dbidBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
  val cBusy = UInt(c.cBusyBits.W)
  val traceTag = Bool()
}

class CCHISNPFlit(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.dbidBits.W)
  val srcID = UInt(c.downstreamNodeIdBits.W)
  val tgtID = UInt(c.upstreamNodeIdBits.W)
  val opcode = UInt(c.snpOpcodeBits.W)
  val addr = UInt(c.snoopAddrBits.W)
  val ns = Bool()
  val traceTag = Bool()
}

class CHISNPFlit(d: ChiParams) extends Bundle {
  val txnID = UInt(d.txnIdBits.W)
  val srcID = UInt(d.nodeIdBits.W)
  val opcode = UInt(d.snpOpcodeBits.W)
  val addr = UInt(d.snoopAddrBits.W)
  val fwdNID = UInt(d.nodeIdBits.W)
  val fwdTxnID = UInt(d.txnIdBits.W)
  val retToSrc = Bool()
  val ns = Bool()
  val traceTag = Bool()
}

class CHIRSPFlit(d: ChiParams) extends Bundle {
  val txnID = UInt(d.txnIdBits.W)
  val srcID = UInt(d.nodeIdBits.W)
  val tgtID = UInt(d.nodeIdBits.W)
  val opcode = UInt(d.rspOpcodeBits.W)
  val dbID = UInt(d.dbidBits.W)
  val respErr = UInt(d.respErrBits.W)
  val resp = UInt(d.respBits.W)
  val fwdState = UInt(d.respBits.W)
  val pCrdType = UInt(4.W)
  val traceTag = Bool()
}

class CHITXREQFlit(d: ChiParams) extends Bundle {
  val txnID = UInt(d.txnIdBits.W)
  val srcID = UInt(d.nodeIdBits.W)
  val tgtID = UInt(d.nodeIdBits.W)
  val opcode = UInt(d.reqOpcodeBits.W)
  val size = UInt(3.W)
  val addr = UInt(d.addrBits.W)
  val ns = Bool()
  val order = UInt(2.W)
  val memAttr = UInt(4.W)
  val likelyShared = Bool()
  val expCompAck = Bool()
  val allowRetry = Bool()
  val pCrdType = UInt(4.W)
  val traceTag = Bool()
}

class CCHITXDATFlit(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.dbidBits.W)
  val srcID = UInt(c.downstreamNodeIdBits.W)
  val tgtID = UInt(c.upstreamNodeIdBits.W)
  val opcode = UInt(1.W)
  val dbID = UInt(c.dbidBits.W)
  val respErr = UInt(c.respErrBits.W)
  val resp = UInt(c.respBits.W)
  val dataSource = UInt(c.dataSourceBits.W)
  val cBusy = UInt(c.cBusyBits.W)
  val dataID = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
  val traceTag = Bool()
}

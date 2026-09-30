package anserl2

import chisel3._

/** Widths taken from Compact CHI 0828 section 9.1 and the CPL2 defaults. */
final case class CompactChiParams(
  addrBits: Int = 48,
  upstreamNodeIdBits: Int = 7,
  downstreamNodeIdBits: Int = 7,
  txnIdBits: Int = 8,
  dbidBits: Int = 8,
  tagAliasBits: Int = 1,
  dataBits: Int = 256,
  dataIdBits: Int = 2,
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
  require(dataIdBits == 2, "Compact CHI DataID uses the 16-byte chunk encoding")
  val byteEnableBits: Int = dataBits / 8
  val dataBytes: Int = dataBits / 8
  val snoopAddrBits: Int = addrBits - 3
}

object CompactChiRespErr {
  val NoError = 0.U(2.W)
  val NDERR = 1.U(2.W)
  val DERR = 2.U(2.W)
}

object DownstreamOpcode {
  val ReadUnique = 0x07.U(7.W)
  val MakeUnique = 0x0c.U(7.W)
  val ReadNotSharedDirty = 0x26.U(7.W)
  val MakeInvalid = 0x0f.U(7.W)
  val CleanShared = 0x10.U(7.W)
  val CleanInvalid = 0x11.U(7.W)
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

class CHITXREQFlit(c: CompactChiParams) extends Bundle {
  val txnID = UInt(c.txnIdBits.W)
  val srcID = UInt(c.upstreamNodeIdBits.W)
  val tgtID = UInt(c.downstreamNodeIdBits.W)
  val opcode = UInt(c.downReqOpcodeBits.W)
  val size = UInt(c.sizeBits.W)
  val addr = UInt(c.addrBits.W)
  val ns = Bool()
  val order = UInt(2.W)
  val memAttr = UInt(4.W)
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

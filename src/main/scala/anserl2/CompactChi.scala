package anserl2

import chisel3._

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
  respBits: Int = 3,
  dataCheck: Option[String] = Some("oddparity"),
  enablePoison: Boolean = true,
  // System Address Map for TXREQ TgtID; unmatched addresses use homeNodeId.
  sam: Seq[SamEntry] = Seq.empty
) {
  require(dataBits == 64 || dataBits == 128 || dataBits == 256 || dataBits == 512)
  Sam.check(sam, addrBits, nodeIdBits)
  val snoopAddrBits: Int = addrBits - 3
  val dataCheckBits: Int = dataBits / 8
  val poisonBits: Int = dataBits / 64
  val byteEnableBits: Int = dataBits / 8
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
  val WriteEvictFull = 0x15.U(7.W)
  val WriteCleanFull = 0x17.U(7.W)
  val WriteUniquePtl = 0x18.U(7.W)
  val WriteUniqueFull = 0x19.U(7.W)
  val WriteBackPtl = 0x1a.U(7.W)
  val WriteBackFull = 0x1b.U(7.W)
  val WriteEvictOrEvict = 0x42.U(7.W)
  val WriteNoSnpPtl = 0x1c.U(7.W)
  val WriteNoSnpFull = 0x1d.U(7.W)
  val ReadNotSharedDirty = 0x26.U(7.W)
  // Compatibility names share the canonical downstream E.b definitions.
  val MakeInvalid = chi.Opcode.MakeInvalid
  val CleanShared = chi.Opcode.CleanShared
  val CleanInvalid = chi.Opcode.CleanInvalid
}

object DownstreamResponseOpcode {
  val SnpResp = 0x01.U(5.W)
  val CompAck = 0x02.U(5.W)
  val RetryAck = 0x03.U(5.W)
  val Comp = 0x04.U(5.W)
  val CompDBIDResp = 0x05.U(5.W)
  val DBIDResp = 0x06.U(5.W)
  val PCrdGrant = 0x07.U(5.W)
  val ReadReceipt = 0x08.U(5.W)
  val SnpRespFwded = 0x09.U(5.W)
  // Completion half of a separated response on the RSP channel.
  val RespSepData = 0x0B.U(5.W)
  // E.b ordered DBID response.
  val DBIDRespOrd = 0x0E.U(5.W)
}

object DownstreamDataOpcode {
  val SnpRespData = 0x01.U(4.W)
  val CopyBackWrData = 0x02.U(4.W)
  val NonCopyBackWrData = 0x03.U(4.W)
  val CompData = 0x04.U(4.W)
  val SnpRespDataPtl = 0x05.U(4.W)
  val SnpRespDataFwded = 0x06.U(4.W)
  val WriteDataCancel = 0x07.U(4.W)
  // Data half of a separated response on the DAT channel.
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
  val SnpDVMOp = 0x0D.U(5.W)
  val SnpSharedFwd = 0x11.U(5.W)
  val SnpCleanFwd = 0x12.U(5.W)
  val SnpOnceFwd = 0x13.U(5.W)
  val SnpNotSharedDirtyFwd = 0x14.U(5.W)
  val SnpPreferUnique = 0x15.U(5.W)
  val SnpPreferUniqueFwd = 0x16.U(5.W)
  val SnpUniqueFwd = 0x17.U(5.W)
}

class CCHIREQ(c: CompactChiParams, cache: CacheParams)
  extends compactchi.CompactChiReqFlit(c, cache.wayBits)

class CCHIEVT(c: CompactChiParams, cache: CacheParams)
  extends compactchi.CompactChiEvtFlit(c, cache.wayBits)

class CCHIRXRSPFlit(c: CompactChiParams) extends compactchi.CompactChiUpRspFlit(c)

class CCHIRXDATFlit(c: CompactChiParams) extends compactchi.CompactChiUpDatFlit(c)

class CCHITXRSPFlit(c: CompactChiParams) extends compactchi.CompactChiDownRspFlit(c)

class CCHISNPFlit(c: CompactChiParams) extends compactchi.CompactChiSnpFlit(c)

class CHISNPFlit(d: ChiParams) extends chi.CHISNP(d)

class CHIRSPFlit(d: ChiParams) extends chi.CHIRSP(d)

class CHITXREQFlit(d: ChiParams) extends chi.CHIREQ(d)

class CCHITXDATFlit(c: CompactChiParams) extends compactchi.CompactChiDownDatFlit(c)

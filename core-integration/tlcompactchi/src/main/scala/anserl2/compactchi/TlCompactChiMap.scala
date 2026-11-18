package anserl2.compactchi

import chisel3._

/** Compact CHI request selected for one TileLink A-channel message. */
class TlAcquireMapping(c: CompactChiParams) extends Bundle {
  /** False is the explicit Unsupported result; the remaining fields are unused. */
  val supported = Bool()
  val opcode = UInt(c.reqOpcodeBits.W)
  val needsCompAck = Bool()
  val mayReturnData = Bool()
}

/** Compact CHI event selected for one TileLink C-channel message. */
class TlReleaseMapping(c: CompactChiParams) extends Bundle {
  val supported = Bool()
  val opcode = UInt(c.evtOpcodeBits.W)
  val carriesData = Bool()
}

/** Compact CHI CompAck selected for one TileLink E-channel message. */
class TlGrantAckMapping(c: CompactChiParams) extends Bundle {
  val supported = Bool()
  val opcode = UInt(c.upRspOpcodeBits.W)
  val txnID = UInt(c.dbidBits.W)
}

/** Compact CHI line address checked for a TileLink AcquireBlock, Release or ReleaseData. */
class TlLineAddrMapping(c: CompactChiParams) extends Bundle {
  /** False is the explicit Unsupported result; addr is then zero. */
  val supported = Bool()
  val addr = UInt(c.addrBits.W)
}

/** Compact CHI Size checked for one TileLink ReadShared or ReadUnique. */
class TlReqSizeMapping(c: CompactChiParams) extends Bundle {
  /** False is the explicit Unsupported result; size is then zero. */
  val supported = Bool()
  val size = UInt(c.sizeBits.W)
}

/** Compact CHI request built from the opcode, line address and size checks.
  *
  * A request exists only when all three checks are supported. The individual
  * check results stay visible so an Unsupported request still shows which part
  * failed; opcode, addr and size are then zero.
  */
class TlRefillRequestMapping(c: CompactChiParams) extends Bundle {
  val supported = Bool()
  val opcode = UInt(c.reqOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
  val size = UInt(c.sizeBits.W)
  val acquireOk = Bool()
  val addrOk = Bool()
  val sizeOk = Bool()
}

/** Compact CHI Evict request built from the clean release and line address checks.
  *
  * An Evict exists only when cOpcode is Release and both the release and line
  * address checks are supported. ReleaseData stays Unsupported here even
  * though release accepts it, because it carries the line. The individual
  * check results stay visible so an Unsupported request still shows which part
  * failed; opcode and addr are then zero.
  */
class TlEvictRequestMapping(c: CompactChiParams) extends Bundle {
  val supported = Bool()
  val opcode = UInt(c.evtOpcodeBits.W)
  val addr = UInt(c.addrBits.W)
  val releaseOk = Bool()
  val addrOk = Bool()
}

/** Compact CHI DataID checked for one data beat of a 64-byte line. */
class TlDataIdMapping(c: CompactChiParams) extends Bundle {
  /** False is the explicit Unsupported result; dataId is then zero. */
  val supported = Bool()
  val dataId = UInt(c.dataIdBits.W)
}

/** TileLink D-channel message selected for one downstream Compact CHI DAT beat. */
class TlGrantDataMapping(c: CompactChiParams) extends Bundle {
  /** False is the explicit Unsupported result; opcode is then zero. */
  val supported = Bool()
  val opcode = UInt(TlCompactChiMap.D.opcodeBits.W)
}

/** TileLink D-channel Grant cap selected for one downstream Compact CHI Resp. */
class TlGrantCapMapping(c: CompactChiParams) extends Bundle {
  /** False is the explicit Unsupported result; param is then zero. */
  val supported = Bool()
  val param = UInt(TlCompactChiMap.D.paramBits.W)
}

/** TileLink GrantData beat built from the opcode, cap and DataID checks.
  *
  * A beat exists only when all three checks are supported. The individual
  * check results stay visible so an Unsupported beat still shows which part
  * failed; opcode, param and dataId are then zero.
  */
class TlRefillBeatMapping(c: CompactChiParams) extends Bundle {
  val supported = Bool()
  val opcode = UInt(TlCompactChiMap.D.opcodeBits.W)
  val param = UInt(TlCompactChiMap.D.paramBits.W)
  val dataId = UInt(c.dataIdBits.W)
  val dataOk = Bool()
  val capOk = Bool()
  val beatOk = Bool()
}

/** First TileLink-to-Compact-CHI map.
  *
  * AcquireBlock, AcquirePerm, Get, Release, ReleaseData and GrantAck are mapped
  * towards Compact CHI, and only downstream DAT CompData towards TileLink. A
  * Get is a transient read: it maps onto ReadOnce, retains no permission and
  * therefore needs no CompAck. Put, atomics, B-channel Probe and C-channel
  * ProbeAck have no entry here and yield `supported === false`, this map's
  * explicit Unsupported result; no Compact CHI opcode is guessed for them.
  */
object TlCompactChiMap {
  // TileLink numeric values are defined locally so that this library does not
  // depend on a TileLink implementation.
  object A {
    val Get = 4
    val AcquireBlock = 6
    val AcquirePerm = 7
  }
  object Grow {
    val NtoB = 0
    val NtoT = 1
    val BtoT = 2
  }
  object C {
    val Release = 6
    val ReleaseData = 7
  }
  object D {
    val opcodeBits = 3
    val paramBits = 3
    /** TileLink AccessAckData, the data response of a transient Get. */
    val AccessAckData = 1
    val Grant = 4
    val GrantData = 5
    val ReleaseAck = 6
  }
  object E {
    val GrantAck = 0
  }
  /** TileLink Grant cap values. toN would grant no capability, so no clean
    * Resp reaches it.
    */
  object Cap {
    val toT = 0
    val toB = 1
    val toN = 2
  }
  /** Compact CHI Resp values carried with CompData and CopyBackWrData.
    *
    * Only SC and UC grant the line clean; the dirty I_PD, SC_PD and UC_PD have
    * no Grant cap here. The manual names a pass-dirty writeback beat
    * CopyBackWrData_UD_PD, but its Resp table has no UD_PD value; UC_PD is the
    * only pass-dirty encoding, so such a beat names it as a Resp and never as a
    * Grant cap.
    */
  object Resp {
    val I = 0
    val SC = 1
    val UC = 2
    val UC_PD = 6
  }

  private def acquireUnsupported(c: CompactChiParams): TlAcquireMapping =
    0.U.asTypeOf(new TlAcquireMapping(c))

  private def releaseUnsupported(c: CompactChiParams): TlReleaseMapping =
    0.U.asTypeOf(new TlReleaseMapping(c))

  private def grantAckUnsupported(c: CompactChiParams): TlGrantAckMapping =
    0.U.asTypeOf(new TlGrantAckMapping(c))

  private def lineAddrUnsupported(c: CompactChiParams): TlLineAddrMapping =
    0.U.asTypeOf(new TlLineAddrMapping(c))

  private def reqSizeUnsupported(c: CompactChiParams): TlReqSizeMapping =
    0.U.asTypeOf(new TlReqSizeMapping(c))

  private def refillRequestUnsupported(c: CompactChiParams): TlRefillRequestMapping =
    0.U.asTypeOf(new TlRefillRequestMapping(c))

  private def evictRequestUnsupported(c: CompactChiParams): TlEvictRequestMapping =
    0.U.asTypeOf(new TlEvictRequestMapping(c))

  private def dataIdUnsupported(c: CompactChiParams): TlDataIdMapping =
    0.U.asTypeOf(new TlDataIdMapping(c))

  private def grantDataUnsupported(c: CompactChiParams): TlGrantDataMapping =
    0.U.asTypeOf(new TlGrantDataMapping(c))

  private def grantCapUnsupported(c: CompactChiParams): TlGrantCapMapping =
    0.U.asTypeOf(new TlGrantCapMapping(c))

  private def refillBeatUnsupported(c: CompactChiParams): TlRefillBeatMapping =
    0.U.asTypeOf(new TlRefillBeatMapping(c))

  /** AcquireBlock NtoB maps onto ReadShared; AcquireBlock NtoT, AcquireBlock
    * BtoT and AcquirePerm map onto ReadUnique. Every mapped acquire needs a
    * CompAck and may return data.
    *
    * Get maps onto the transient ReadOnce only for grow/param 0. The line is
    * returned without a retained permission, so the read needs no CompAck and
    * may return data; it completes once all of its data beats arrive. Any
    * other grow/param value is Unsupported.
    */
  def acquire(c: CompactChiParams, aOpcode: UInt, grow: UInt): TlAcquireMapping = {
    val acquireBlock = aOpcode === A.AcquireBlock.U
    // AcquirePerm always needs the line as unique, so its grow value does not
    // select the request.
    val readUnique = aOpcode === A.AcquirePerm.U ||
      (acquireBlock && (grow === Grow.NtoT.U || grow === Grow.BtoT.U))
    // A Get has no grow value; param 0 is the only accepted encoding.
    val get = aOpcode === A.Get.U && grow === 0.U
    val result = Wire(new TlAcquireMapping(c))
    result := acquireUnsupported(c)
    when(acquireBlock && grow === Grow.NtoB.U) {
      result.supported := true.B
      result.opcode := CompactChiOpcode.Req.ReadShared
      result.needsCompAck := true.B
      result.mayReturnData := true.B
    }
    when(readUnique) {
      result.supported := true.B
      result.opcode := CompactChiOpcode.Req.ReadUnique
      result.needsCompAck := true.B
      result.mayReturnData := true.B
    }
    when(get) {
      result.supported := true.B
      result.opcode := CompactChiOpcode.Req.ReadOnce
      result.needsCompAck := false.B
      result.mayReturnData := true.B
    }
    result
  }

  /** Address check for AcquireBlock, Release and ReleaseData.
    *
    * The address must fit in the Compact CHI address field and be cache-line
    * aligned. A wider address is Unsupported rather than truncated into the
    * field.
    */
  def lineAddr(c: CompactChiParams, addr: UInt): TlLineAddrMapping = {
    val result = Wire(new TlLineAddrMapping(c))
    result := lineAddrUnsupported(c)
    val fits = (addr.pad(c.addrBits + 1) >> c.addrBits) === 0.U
    val aligned = addr(5, 0) === 0.U
    when(fits && aligned) {
      result.supported := true.B
      result.addr := addr(c.addrBits - 1, 0)
    }
    result
  }

  /** Size check for ReadShared and ReadUnique.
    *
    * Compact CHI uses Size 6 for a 64-byte cache line. Every other Size is
    * Unsupported. Evict carries no Size field.
    */
  def reqSize(c: CompactChiParams, size: UInt): TlReqSizeMapping = {
    val result = Wire(new TlReqSizeMapping(c))
    result := reqSizeUnsupported(c)
    when(size === 6.U) {
      result.supported := true.B
      result.size := size
    }
    result
  }

  /** Combined check for one refill request (an AcquireBlock, AcquirePerm or
    * Get).
    *
    * The request is supported only when the opcode, line address and size
    * checks are all supported; opcode, addr and size then come from those
    * checks. Any failed check leaves the request Unsupported with opcode, addr
    * and size zero, while acquireOk, addrOk and sizeOk still report which
    * checks passed.
    */
  def refillRequest(c: CompactChiParams, aOpcode: UInt, grow: UInt, addr: UInt, size: UInt): TlRefillRequestMapping = {
    val acquireResult = acquire(c, aOpcode, grow)
    val addrResult = lineAddr(c, addr)
    val sizeResult = reqSize(c, size)
    val result = Wire(new TlRefillRequestMapping(c))
    result := refillRequestUnsupported(c)
    result.acquireOk := acquireResult.supported
    result.addrOk := addrResult.supported
    result.sizeOk := sizeResult.supported
    when(acquireResult.supported && addrResult.supported && sizeResult.supported) {
      result.supported := true.B
      result.opcode := acquireResult.opcode
      result.addr := addrResult.addr
      result.size := sizeResult.size
    }
    result
  }

  /** DataID check for one beat of a 64-byte line.
    *
    * A 64-byte line has 512 / dataBits beats, so only the beat indices below
    * that count are legal. A wider DataID is Unsupported rather than truncated
    * into the field.
    */
  def dataId(c: CompactChiParams, dataId: UInt): TlDataIdMapping = {
    val result = Wire(new TlDataIdMapping(c))
    result := dataIdUnsupported(c)
    val beats = 512 / c.dataBits
    val fits = (dataId.pad(c.dataIdBits + 1) >> c.dataIdBits) === 0.U
    when(fits && (dataId < beats.U)) {
      result.supported := true.B
      result.dataId := dataId
    }
    result
  }

  /** Release maps onto Evict without data; ReleaseData maps onto WriteBackFull
    * and carries the line. The core sends no CompAck for either, so neither has
    * a CompAck field. ProbeAck and ProbeAckData are Unsupported.
    */
  def release(c: CompactChiParams, cOpcode: UInt): TlReleaseMapping = {
    val result = Wire(new TlReleaseMapping(c))
    result := releaseUnsupported(c)
    when(cOpcode === C.Release.U) {
      result.supported := true.B
      result.opcode := CompactChiOpcode.Evt.Evict
    }
    when(cOpcode === C.ReleaseData.U) {
      result.supported := true.B
      result.opcode := CompactChiOpcode.Evt.WriteBackFull
      result.carriesData := true.B
    }
    result
  }

  /** Combined check for one clean evict request.
    *
    * The request is supported only when cOpcode is Release and the release and
    * line address checks are both supported; opcode and addr then come from
    * those checks. ReleaseData is Unsupported here even though release accepts
    * it, because it carries the line. Any failed check leaves the request
    * Unsupported with opcode and addr zero, while releaseOk and addrOk still
    * report which checks passed.
    */
  def evictRequest(c: CompactChiParams, cOpcode: UInt, addr: UInt): TlEvictRequestMapping = {
    val releaseResult = release(c, cOpcode)
    val addrResult = lineAddr(c, addr)
    val result = Wire(new TlEvictRequestMapping(c))
    result := evictRequestUnsupported(c)
    result.releaseOk := releaseResult.supported
    result.addrOk := addrResult.supported
    when(cOpcode === C.Release.U && releaseResult.supported && addrResult.supported) {
      result.supported := true.B
      result.opcode := releaseResult.opcode
      result.addr := addrResult.addr
    }
    result
  }

  /** GrantAck maps onto the upstream CompAck. */
  def grantAck(c: CompactChiParams, eOpcode: UInt, dbID: UInt): TlGrantAckMapping = {
    val result = Wire(new TlGrantAckMapping(c))
    result := grantAckUnsupported(c)
    when(eOpcode === E.GrantAck.U) {
      result.supported := true.B
      result.opcode := CompactChiOpcode.Rsp.CompAck
      result.txnID := grantAckTxnID(dbID)
    }
    result
  }

  /** TxnID of the upstream CompAck.
    *
    * The CompAck TxnID is the DBID that the Completer returned in the earlier
    * Comp or CompData, not the TileLink source or sink, so it passes through
    * unchanged.
    */
  def grantAckTxnID(dbID: UInt): UInt = dbID

  /** Downstream DAT CompData for an Acquire refill maps onto TileLink GrantData.
    *
    * CompData is the only data beat an Acquire receives; every other DAT opcode
    * is Unsupported here. A ReadOnce Get reuses the same CompData DAT opcode but
    * is returned as AccessAckData by TlRefillGrant, selected from the issued
    * opcode stored in its refill entry.
    */
  def grantData(c: CompactChiParams, datOpcode: UInt): TlGrantDataMapping = {
    val result = Wire(new TlGrantDataMapping(c))
    result := grantDataUnsupported(c)
    when(datOpcode === CompactChiOpcode.Dat.CompData) {
      result.supported := true.B
      result.opcode := D.GrantData.U
    }
    result
  }

  /** Grant cap for the Resp carried by the CompData mapped onto GrantData.
    *
    * SC is shared and clean, so the line is granted toB. UC is unique and clean,
    * so it is granted toT. I, the reserved encodings and the dirty I_PD, SC_PD
    * and UC_PD are Unsupported; their dirty information is not dropped to make a
    * clean cap.
    */
  def grantCap(c: CompactChiParams, resp: UInt): TlGrantCapMapping = {
    val result = Wire(new TlGrantCapMapping(c))
    result := grantCapUnsupported(c)
    when(resp === Resp.SC.U) {
      result.supported := true.B
      result.param := Cap.toB.U
    }
    when(resp === Resp.UC.U) {
      result.supported := true.B
      result.param := Cap.toT.U
    }
    result
  }

  /** Combined check for one downstream DAT refill beat.
    *
    * The beat is supported only when the GrantData opcode, the clean Grant cap
    * and the DataID checks are all supported; opcode, param and dataId then
    * come from those checks. Any failed check leaves the beat Unsupported with
    * opcode, param and dataId zero, while dataOk, capOk and beatOk still report
    * which checks passed.
    */
  def refillBeat(c: CompactChiParams, datOpcode: UInt, resp: UInt, dataId: UInt): TlRefillBeatMapping = {
    val dataResult = grantData(c, datOpcode)
    val capResult = grantCap(c, resp)
    val beatResult = TlCompactChiMap.dataId(c, dataId)
    val result = Wire(new TlRefillBeatMapping(c))
    result := refillBeatUnsupported(c)
    result.dataOk := dataResult.supported
    result.capOk := capResult.supported
    result.beatOk := beatResult.supported
    when(dataResult.supported && capResult.supported && beatResult.supported) {
      result.supported := true.B
      result.opcode := dataResult.opcode
      result.param := capResult.param
      result.dataId := beatResult.dataId
    }
    result
  }
}

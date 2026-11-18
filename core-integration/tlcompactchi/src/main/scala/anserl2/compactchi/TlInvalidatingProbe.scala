package anserl2.compactchi

import chisel3._
import chisel3.util.{Cat, Decoupled, Enum, Fill}

/** Selected TileLink B-channel fields of the one Probe this seam issues.
  *
  * This is not the full TLBundleB. It keeps the fixed B fields a Probe needs:
  * opcode, param, size, source, address, data mask, data and corrupt. TileLink
  * B carries no user and no echo field, and a Probe never corrupts its payload,
  * so corrupt is driven low here. The data width is the 256-bit line beat.
  */
class TlProbeB(c: CompactChiParams, sourceBits: Int) extends Bundle {
  require(c.dataBits == 256)
  require(sourceBits >= 1)

  val opcode = UInt(3.W)
  val param = UInt(2.W)
  val size = UInt(3.W)
  val source = UInt(sourceBits.W)
  val address = UInt(c.addrBits.W)
  val mask = UInt(c.byteEnableBits.W)
  val data = UInt(c.dataBits.W)
  val corrupt = Bool()
}

/** One outstanding Compact CHI Snoop translated to the exact alias carried by
  * the mainline SNP TagAlias field. The physical address remains unchanged;
  * XiangShan Probe data[2:1] carries TagAlias and bit 0 (needData) is zero.
  * A clean C report returns SnpResp. A dirty C report reserves both data beats
  * before returning SnpRespData, except SnpMakeInvalid which consumes the line
  * and returns only SnpResp_I. C.source belongs to the writeback queue and need
  * not equal B.source. Snoop IDs, node IDs and TraceTag are retained exactly.
  * This module never scans unrelated aliases or changes cache control.
  */
class TlInvalidatingProbe(c: CompactChiParams, sourceBits: Int = 6, aliasBits: Int = 1) extends Module {
  require(c.dataBits == 256)
  require(c.dataIdBits == 1)
  require(aliasBits >= 0 && aliasBits <= 2 && aliasBits == c.tagAliasBits,
    "native XiangShan Probe payload supports zero to two exact TagAlias bits")
  require(sourceBits >= 1)

  private val params = c
  val io = IO(new Bundle {
    val snoop = Flipped(Decoupled(new CompactChiSnpFlit(params)))
    val probeSource = Input(UInt(sourceBits.W))
    val b = Decoupled(new TlProbeB(params, sourceBits))
    val c = Flipped(Decoupled(new TlUpstreamCReq(params, sourceBits, params.addrBits)))
    val txRsp = Decoupled(new CompactChiUpRspFlit(params))
    val txDat = Decoupled(new CompactChiUpDatFlit(params))
    /** snoop.valid with ns high or an address this seam cannot probe. */
    val unsupportedSnoop = Output(Bool())
    /** c.valid with no expected message or with fields that cannot be accepted. */
    val unexpectedC = Output(Bool())
  })

  // TileLink B and C values used by this seam. They stay local so the library
  // does not depend on a TileLink implementation; the params match the C
  // permission values the existing release boundary already uses.
  private val probeOpcode = 6.U(3.W)
  private val probeAckOpcode = 4.U(3.W)
  private val probeAckDataOpcode = 5.U(3.W)
  private val paramTtoB = 0.U(3.W)
  private val paramTtoN = 1.U(3.W)
  private val paramBtoN = 2.U(3.W)
  private val paramTtoT = 3.U(3.W)
  private val paramBtoB = 4.U(3.W)
  private val paramNtoN = 5.U(3.W)
  // TL Probe caps. The B param field is two bits, while a C param is three.
  private val probeCapToT = 0.U(2.W)
  private val probeCapToB = 1.U(2.W)
  private val probeCapToN = 2.U(2.W)

  // Final client permissions and Compact CHI 0828 section 9.2.17 Resp values.
  // The clean permissions use the same values as I, SC and UC; a data response
  // adds the PD bit (4), giving I_PD=4, SC_PD=5 and UC_PD=6. The shared mapping
  // object holds the D-channel Grant caps and has no snoop PD values, so they
  // are named here instead of changing that mapping.
  private val permI = 0.U(2.W)
  private val permSC = 1.U(2.W)
  private val permUC = 2.U(2.W)
  private val respI = 0.U(3.W)
  private val respPDBit = 4.U(3.W)

  private val idle :: presentB :: awaitAck :: awaitBeat1 :: sendRsp :: sendDat0 :: sendDat1 :: Nil = Enum(7)
  val state = RegInit(idle)
  // Response context: the complete accepted snoop, the sampled TL routing
  // source and the reconstructed physical line.
  val snp = RegInit(0.U.asTypeOf(new CompactChiSnpFlit(params)))
  val line = RegInit(0.U(params.addrBits.W))
  val tlSource = RegInit(0.U(sourceBits.W))
  val alias = RegInit(0.U(math.max(1, aliasBits).W))
  // Header and first beat of the pending ProbeAckData.
  val hdrOpcode = Reg(UInt(3.W))
  val hdrParam = Reg(UInt(3.W))
  val hdrSize = Reg(UInt(3.W))
  val hdrSource = Reg(UInt(sourceBits.W))
  val hdrAddress = Reg(UInt(params.addrBits.W))
  // The one reserved dirty line for the accepted Snoop.
  val dirtyValid = RegInit(false.B)
  val data0 = Reg(UInt(params.dataBits.W))
  val data1 = Reg(UInt(params.dataBits.W))
  // Highest final client permission seen so far in this snoop.
  val aggregatePerm = RegInit(permI)


  // The SNP opcode is at most two bits, so every value the parameter can express
  // is one of the four defined snoops and no encoding is left unsupported.
  private def probeCapOf(opcode: UInt): UInt = {
    if (c.snpOpcodeBits >= 2) {
      Mux(opcode === CompactChiOpcode.Snp.SnpToClean, probeCapToT,
        Mux(opcode === CompactChiOpcode.Snp.SnpToShared, probeCapToB, probeCapToN))
    } else {
      probeCapToN
    }
  }

  private val cap = probeCapOf(snp.opcode)
  private val makeInvalidSnoop = snp.opcode === CompactChiOpcode.Snp.SnpMakeInvalid

  // The SNP Addr field is the byte address shifted right by three, so shifting
  // it back rebuilds the line, and bits (2,0) of the field are the line offset
  // that must be zero for a 64-byte line probe.
  val lineAddr = Cat(io.snoop.bits.addr, 0.U(3.W))
  val supported = !io.snoop.bits.ns &&
    io.snoop.bits.addr(2, 0) === 0.U

  val isIdle = state === idle
  val isPresentB = state === presentB
  val isAwaitAck = state === awaitAck
  val isAwaitBeat1 = state === awaitBeat1
  val isSendRsp = state === sendRsp
  val isSendDat0 = state === sendDat0
  val isSendDat1 = state === sendDat1

  // A C message belongs to the current phase only when it names the captured
  // physical line at the full 64-byte size and is not corrupt. C.source is
  // deliberately not compared: it is a writeback-queue identifier.
  val lineMatches = io.c.bits.size === 6.U &&
    io.c.bits.address === line &&
    !io.c.bits.corrupt
  // The accepted no-data params are exactly the row of the selected cap in the
  // XiangShan onProbe table.
  val capAckParam = Mux(cap === probeCapToT,
    io.c.bits.param === paramTtoT || io.c.bits.param === paramBtoB || io.c.bits.param === paramNtoN,
    Mux(cap === probeCapToB,
      io.c.bits.param === paramTtoB || io.c.bits.param === paramBtoB || io.c.bits.param === paramNtoN,
      io.c.bits.param === paramTtoN || io.c.bits.param === paramBtoN || io.c.bits.param === paramNtoN))
  // needData is low, so the only data-bearing answer is the dirty row of the
  // selected cap. Its param is checked exactly, and a second dirty line cannot
  // be stored while one is already reserved.
  val capDataParam = Mux(cap === probeCapToT, paramTtoT,
    Mux(cap === probeCapToB, paramTtoB, paramTtoN))
  val ackAccept = io.c.bits.opcode === probeAckOpcode &&
    capAckParam &&
    lineMatches
  val ackDataAccept = io.c.bits.opcode === probeAckDataOpcode &&
    io.c.bits.param === capDataParam &&
    lineMatches &&
    !dirtyValid
  val beat1Accept = io.c.bits.opcode === hdrOpcode &&
    io.c.bits.param === hdrParam &&
    io.c.bits.size === hdrSize &&
    io.c.bits.source === hdrSource &&
    io.c.bits.address === hdrAddress &&
    !io.c.bits.corrupt

  // Final client state after each accepted cap row. For no data, TtoB, BtoB and
  // TtoT name the clean state, NtoN names Nothing, and every toN answer names
  // Nothing.
  val rowFinalNoData = Mux(cap === probeCapToT,
    Mux(io.c.bits.param === paramTtoT, permUC,
      Mux(io.c.bits.param === paramBtoB, permSC, permI)),
    Mux(cap === probeCapToB,
      Mux(io.c.bits.param === paramNtoN, permI, permSC),
      permI))
  // A data-bearing answer can only be the Dirty row: toT ends in UC, toB in
  // Branch/SC and toN in Nothing.
  val rowFinalDirty = Mux(cap === probeCapToT, permUC,
    Mux(cap === probeCapToB, permSC, permI))

  val cAccept = (isAwaitAck && (ackAccept || ackDataAccept)) || (isAwaitBeat1 && beat1Accept)
  io.c.ready := cAccept
  // Everything else is diagnosed and left unconsumed, so a wrong message can
  // never replace a stored beat or advance a phase.
  io.unexpectedC := io.c.valid && !cAccept

  // The snoop is ready only while idle, which also holds the next snoop off
  // until the whole reply has been accepted. unsupportedSnoop looks only at the
  // presented fields, so a supported snoop merely waiting for the seam is not
  // reported.
  io.snoop.ready := isIdle && supported
  io.unsupportedSnoop := io.snoop.valid && !supported

  io.b.valid := isPresentB
  io.b.bits.opcode := probeOpcode
  io.b.bits.param := cap
  io.b.bits.size := 6.U
  io.b.bits.source := tlSource
  io.b.bits.address := line
  io.b.bits.mask := Fill(params.byteEnableBits, 1.U)
  // The captured TagAlias rides in local TL B data[2:1]; bit 0 is
  // needData and stays low for every cap. The CHI address is never used for the
  // alias.
  io.b.bits.data := Cat(alias, 0.U(1.W)).pad(params.dataBits)
  io.b.bits.corrupt := false.B

  io.txRsp.valid := isSendRsp
  io.txRsp.bits := CompactChiEdge.snoopResponse(params, snp,
    Mux(makeInvalidSnoop, respI, aggregatePerm), CompactChiRespErr.NoError)

  io.txDat.valid := isSendDat0 || isSendDat1
  io.txDat.bits.txnID := snp.txnID
  io.txDat.bits.srcID := snp.tgtID
  io.txDat.bits.tgtID := snp.srcID
  io.txDat.bits.opcode := CompactChiOpcode.Dat.SnpRespData
  io.txDat.bits.respErr := CompactChiRespErr.NoError
  io.txDat.bits.resp := aggregatePerm | respPDBit
  io.txDat.bits.dataID := Mux(isSendDat1, 1.U, 0.U)
  io.txDat.bits.data := Mux(isSendDat1, data1, data0)
  io.txDat.bits.byteEnable := Fill(params.byteEnableBits, 1.U)
  io.txDat.bits.traceTag := snp.traceTag

  // One Snoop targets one precise cached alias. Wait for its entire C reply.
  private def finishPhase(rowPerm: UInt, replyData: Bool): Unit = {
    aggregatePerm := rowPerm
    state := Mux(replyData, sendDat0, sendRsp)
  }

  when(isIdle && io.snoop.fire) {
    snp := io.snoop.bits
    line := lineAddr
    tlSource := io.probeSource
    alias := io.snoop.bits.tagAlias
    dirtyValid := false.B
    aggregatePerm := permI
    state := presentB
  }

  when(isPresentB && io.b.fire) {
    state := awaitAck
  }

  when(isAwaitAck && io.c.fire) {
    when(ackAccept) {
      finishPhase(rowFinalNoData, dirtyValid && !makeInvalidSnoop)
    }.otherwise {
      // The only other message accepted in this state is the first beat of a
      // dirty line. Its header and payload are saved until the matching second
      // beat arrives.
      hdrOpcode := io.c.bits.opcode
      hdrParam := io.c.bits.param
      hdrSize := io.c.bits.size
      hdrSource := io.c.bits.source
      hdrAddress := io.c.bits.address
      data0 := io.c.bits.data
      state := awaitBeat1
    }
  }

  when(isAwaitBeat1 && io.c.fire) {
    data1 := io.c.bits.data
    dirtyValid := true.B
    finishPhase(rowFinalDirty, !makeInvalidSnoop)
  }

  when(isSendRsp && io.txRsp.fire) {
    dirtyValid := false.B
    state := idle
  }

  when(isSendDat0 && io.txDat.fire) {
    state := sendDat1
  }

  when(isSendDat1 && io.txDat.fire) {
    dirtyValid := false.B
    state := idle
  }
}

package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Valid}

/** Selected TileLink E-channel field at the upstream grant acknowledgement
  * boundary.
  *
  * This cut carries only the refill scoreboard sink. It has no E opcode: the
  * selected-field boundary here has no opcode field, and the port supplies
  * GrantAck when it drives the Compact CHI seam.
  */
class TlUpstreamEReq(c: CompactChiParams) extends Bundle {
  require(c.txnIdBits > 0)
  val sink = UInt(c.txnIdBits.W)
}

/** One bounded selected-field upstream port built from the existing A, C and D
  * adapters, TlUpstreamBridge and the serial invalidating Probe.
  *
  * The A adapter drives the refill request seam, the C adapter drives the clean
  * evict and writeback seams, and the D adapter owns the selected TileLink D
  * channel. A Get with param 0 maps onto the transient ReadOnce: its line is
  * returned as AccessAckData with D.sink 0 and its refill entry retires from
  * the D-bank acceptance, so no CompAck or E is needed. The E input reaches the
  * refill bridge as a GrantAck with its sink unchanged. The public CHI ports
  * are the bridge's existing partial seams (refillChi, evictChi, wbChi, rsp,
  * refillDat, compAck, wbDatOut) plus the
  * probe's snoop seam (snoop, b, probeRsp, probeDat). They are not a
  * CompactChiRequesterIO: all four Compact CHI snoop opcodes are supported here,
  * while alias, attribute, error, the TraceTag handling outside the probe and
  * the eventual XiangShan system wiring remain outside this cut.
  * This top is not a real core and not a full CHI endpoint: the node identity of
  * every CHI message and the mapping from a snoop's node to probeSource belong
  * to the caller, and no traceTag or alias dropping is claimed.
  *
  * The C input is shared by the voluntary release boundary and the Probe, and it
  * is demultiplexed per message, never per beat. ProbeAck and ProbeAckData
  * (opcode 4 and 5) belong to the Probe, Release and ReleaseData (opcode 6 and
  * 7) belong to the release boundary, and every other opcode is refused. Only
  * the selected consumer sees a valid C and only its ready returns to the port,
  * so one C message is never offered to both and a supported message is never
  * silently consumed. A second beat cannot be recognised from its own fields
  * alone, so the first accepted data-bearing beat locks its consumer until the
  * continuation is accepted. A changed continuation opcode is still offered to
  * that locked consumer and refused there instead of being rerouted into the
  * other one, which would interleave two messages. C.source is passed through
  * unchanged: a TileLink C source is a writeback-queue identifier, never the
  * selector of a CHI transaction.
  *
  * The Probe gates nothing. Voluntary requests, voluntary responses and every
  * CHI seam keep flowing while a Probe is active, because a blocked voluntary
  * release can be exactly what the L1 needs before it answers the pending
  * ProbeAck, and a complete voluntary line waiting for the backend writeback
  * header must not stop the Probe's own C answers.
  *
  * The bridge keeps writeBase at idBase + evictEntries internally; this port
  * does not redefine it. There is no queue, extra arbitration, remapping or
  * second scoreboard, and no CHI transmit arbitration: refillChi, evictChi,
  * wbChi, compAck, wbDatOut, probeRsp and probeDat stay separate seams. Every
  * request and response follows one child-to-child path; the only response
  * selection is the existing TlUpstreamDPort round-robin. The one state this
  * module adds beyond its children is the C owner lock.
  */
class TlUpstreamPort(
  c: CompactChiParams,
  sourceBits: Int = 6,
  addressBits: Int = 48,
  refillEntries: Int = 4,
  evictEntries: Int = 4,
  idBase: Int = 4,
  aliasBits: Int = 1,
  refillLookahead: Boolean = false,
  fullLineAcquirePerm: Boolean = false
) extends Module {
  require(c.dataBits == 256)
  require(c.dataIdBits == 1)
  require(sourceBits >= 1)
  require(addressBits >= 6 && addressBits <= 64)
  require(refillEntries >= 1 && refillEntries <= (1 << c.txnIdBits))
  require(evictEntries >= 1)
  require(idBase >= refillEntries)
  require(idBase + evictEntries <= (1 << c.txnIdBits))
  require(idBase + evictEntries + 1 <= (1 << c.txnIdBits))
  require(aliasBits >= 0 && aliasBits <= 2 && aliasBits == c.tagAliasBits)

  private val params = c

  val io = IO(new Bundle {
    val a = Flipped(Decoupled(new TlUpstreamAReq(sourceBits, addressBits)))
    val c = Flipped(Decoupled(new TlUpstreamCReq(params, sourceBits, addressBits)))
    val d = Decoupled(new TlUpstreamDResp(params, sourceBits))
    val refillHint = Option.when(refillLookahead)(Output(Valid(new TlRefillHint(sourceBits))))
    val keywordSources = Option.when(refillLookahead)(Input(UInt((1 << sourceBits).W)))
    val e = Flipped(Decoupled(new TlUpstreamEReq(params)))
    val unsupportedA = Output(Bool())
    val unsupportedC = Output(Bool())

    /** Upstream snoop seam owned by the probe child. */
    val snoop = Flipped(Decoupled(new CompactChiSnpFlit(params)))
    /** TileLink B routing source of the Probe; the caller maps the node here. */
    val probeSource = Input(UInt(sourceBits.W))
    /** B-channel Probe issued by the probe child. */
    val b = Decoupled(new TlProbeB(params, sourceBits))
    /** Upstream snoop response produced by the probe child. */
    val probeRsp = Decoupled(new CompactChiUpRspFlit(params))
    /** Upstream snoop data produced by the probe child. */
    val probeDat = Decoupled(new CompactChiUpDatFlit(params))
    /** snoop.valid with a snoop this seam cannot probe. */
    val unsupportedSnoop = Output(Bool())

    /** Existing refill request seam from the bridge. */
    val refillChi = Decoupled(new TlRefillTxnOut(params))
    /** Existing clean evict seam from the bridge. */
    val evictChi = Decoupled(new TlEvictTxnOut(params))
    /** Existing writeback request seam from the bridge. */
    val wbChi = Decoupled(new TlWriteBackTxnOut(params))
    /** Shared downstream response seam; the bridge demultiplexes by txnID. */
    val rsp = Flipped(Decoupled(new TlCompactChiRsp(params)))
    /** Downstream CompData seam for the refill bridge. */
    val refillDat = Flipped(Decoupled(new TlRefillGrantReq(params)))
    /** Upstream CompAck seam produced by the refill bridge. */
    val compAck = Decoupled(new TlRefillCompAckOut(params))
    /** Buffered CopyBackWrData seam produced by the writeback path. */
    val wbDatOut = Decoupled(new TlCopyBackBufOut(params))
  })

  val aPort = Module(new TlUpstreamAPort(c, sourceBits, addressBits))
  val cPort = Module(new TlUpstreamCPort(c, sourceBits, addressBits))
  val dPort = Module(new TlUpstreamDPort(c, sourceBits, refillEntries, refillLookahead))
  io.refillHint.foreach(_ := dPort.io.refillHint.get)
  dPort.io.keywordSources.foreach(_ := io.keywordSources.get)
  val bridge = Module(new TlUpstreamBridge(c, refillEntries, evictEntries, idBase, sourceBits, fullLineAcquirePerm))
  val probe = Module(new TlInvalidatingProbe(c, sourceBits, aliasBits))

  aPort.io.a.valid := io.a.valid
  aPort.io.a.bits := io.a.bits
  io.a.ready := aPort.io.a.ready

  // The two C opcode groups. ProbeAck and ProbeAckData are the Probe's answers,
  // Release and ReleaseData are the voluntary releases the C adapter drains.
  private val probeAckOpcode = 4.U(3.W)
  private val probeAckDataOpcode = 5.U(3.W)
  private val releaseOpcode = TlCompactChiMap.C.Release.U(3.W)
  private val releaseDataOpcode = TlCompactChiMap.C.ReleaseData.U(3.W)

  // The owner of the line that the first accepted data-bearing beat belongs to.
  // It is registered, so the lock never depends on the current valid or ready.
  val ownerLocked = RegInit(false.B)
  val ownerIsProbe = RegInit(false.B)

  val probeOpcode = io.c.bits.opcode === probeAckOpcode || io.c.bits.opcode === probeAckDataOpcode
  val cPortOpcode = io.c.bits.opcode === releaseOpcode || io.c.bits.opcode === releaseDataOpcode
  // A 64-byte ProbeAckData or ReleaseData is answered by exactly one further
  // beat. A clean ProbeAck or Release is a whole message on its own.
  val firstDataBeat = (io.c.bits.opcode === probeAckDataOpcode ||
    io.c.bits.opcode === releaseDataOpcode) && io.c.bits.size === 6.U

  // The Probe's C address field is the CHI address width while this port may
  // accept a wider C address. A wider address is checked before it is narrowed,
  // so a high address bit can never alias onto a matching line.
  val addressFits = if (addressBits > params.addrBits) {
    io.c.bits.address(addressBits - 1, params.addrBits) === 0.U
  } else {
    true.B
  }
  val probeAddress = if (addressBits > params.addrBits) {
    io.c.bits.address(params.addrBits - 1, 0)
  } else if (addressBits < params.addrBits) {
    io.c.bits.address.pad(params.addrBits)
  } else {
    io.c.bits.address
  }

  val toProbe = Mux(ownerLocked, ownerIsProbe, probeOpcode)
  val toCPort = Mux(ownerLocked, !ownerIsProbe, cPortOpcode)

  cPort.io.c.valid := io.c.valid && toCPort
  cPort.io.c.bits := io.c.bits

  probe.io.c.valid := io.c.valid && toProbe && addressFits
  probe.io.c.bits.opcode := io.c.bits.opcode
  probe.io.c.bits.param := io.c.bits.param
  probe.io.c.bits.size := io.c.bits.size
  probe.io.c.bits.source := io.c.bits.source
  probe.io.c.bits.address := probeAddress
  probe.io.c.bits.data := io.c.bits.data
  probe.io.c.bits.corrupt := io.c.bits.corrupt

  io.c.ready := Mux(toProbe, probe.io.c.ready && addressFits,
    Mux(toCPort, cPort.io.c.ready, false.B))

  // Only the selected consumer's diagnostic counts. An unrecognised opcode and
  // a wide address the Probe cannot hold are refused at this boundary, before
  // either consumer could be reported as the source of the problem.
  val addressRefused = io.c.valid && toProbe && !addressFits
  val opcodeRefused = io.c.valid && !ownerLocked && !probeOpcode && !cPortOpcode
  io.unsupportedC := addressRefused || opcodeRefused ||
    (toProbe && probe.io.unexpectedC) || (toCPort && cPort.io.unsupported)

  when(io.c.fire) {
    when(ownerLocked) {
      // The continuation was accepted, so the message is whole and the next C
      // message is selected by its own opcode again.
      ownerLocked := false.B
    }.elsewhen(firstDataBeat) {
      ownerLocked := true.B
      ownerIsProbe := toProbe
    }
  }

  probe.io.snoop.valid := io.snoop.valid
  probe.io.snoop.bits := io.snoop.bits
  io.snoop.ready := probe.io.snoop.ready
  probe.io.probeSource := io.probeSource

  io.b.valid := probe.io.b.valid
  io.b.bits := probe.io.b.bits
  probe.io.b.ready := io.b.ready

  io.probeRsp.valid := probe.io.txRsp.valid
  io.probeRsp.bits := probe.io.txRsp.bits
  probe.io.txRsp.ready := io.probeRsp.ready

  io.probeDat.valid := probe.io.txDat.valid
  io.probeDat.bits := probe.io.txDat.bits
  probe.io.txDat.ready := io.probeDat.ready

  io.unsupportedSnoop := probe.io.unsupportedSnoop

  io.d.valid := dPort.io.d.valid
  io.d.bits := dPort.io.d.bits
  dPort.io.d.ready := io.d.ready

  bridge.io.refillAckIn.valid := io.e.valid
  bridge.io.refillAckIn.bits.eOpcode := TlCompactChiMap.E.GrantAck.U
  bridge.io.refillAckIn.bits.sink := io.e.bits.sink
  io.e.ready := bridge.io.refillAckIn.ready

  io.unsupportedA := aPort.io.unsupported

  aPort.io.refillReq <> bridge.io.refillReq
  cPort.io.evictReq <> bridge.io.evictReq
  cPort.io.wbReq <> bridge.io.wbReq
  cPort.io.wbDatIn <> bridge.io.wbDatIn

  bridge.io.refillGrantOut <> dPort.io.grantData
  bridge.io.refillGrant <> dPort.io.grant
  bridge.io.evictReleaseAck <> dPort.io.evictAck
  bridge.io.wbReleaseAck <> dPort.io.writebackAck

  io.refillChi.valid := bridge.io.refillChi.valid
  io.refillChi.bits := bridge.io.refillChi.bits
  bridge.io.refillChi.ready := io.refillChi.ready

  io.evictChi.valid := bridge.io.evictChi.valid
  io.evictChi.bits := bridge.io.evictChi.bits
  bridge.io.evictChi.ready := io.evictChi.ready

  io.wbChi.valid := bridge.io.wbChi.valid
  io.wbChi.bits := bridge.io.wbChi.bits
  bridge.io.wbChi.ready := io.wbChi.ready

  bridge.io.rsp.valid := io.rsp.valid
  bridge.io.rsp.bits := io.rsp.bits
  io.rsp.ready := bridge.io.rsp.ready

  bridge.io.refillDat.valid := io.refillDat.valid
  bridge.io.refillDat.bits := io.refillDat.bits
  io.refillDat.ready := bridge.io.refillDat.ready

  io.compAck.valid := bridge.io.refillCompAck.valid
  io.compAck.bits := bridge.io.refillCompAck.bits
  bridge.io.refillCompAck.ready := io.compAck.ready

  io.wbDatOut.valid := bridge.io.wbDatOut.valid
  io.wbDatOut.bits := bridge.io.wbDatOut.bits
  bridge.io.wbDatOut.ready := io.wbDatOut.ready
}

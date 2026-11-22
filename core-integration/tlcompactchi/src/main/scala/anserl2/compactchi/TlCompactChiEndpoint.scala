package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Valid}

/** Explicit identity and attribute configuration for one TileLink requester
  * behind the single Compact CHI completer of this endpoint.
  *
  * Nothing is guessed: the requester node, the completer it addresses, the
  * TileLink B routing source of a Probe and both MemAttr values are supplied by
  * the caller. readMemAttr is the full four-bit REQ MemAttr field of every
  * refill request. eventAllocate is the one EVT Allocate bit, which is the only
  * attribute an EVT flit can carry; the EVT AllocHint has no field in this
  * profile.
  */
final case class TlCompactChiEndpointConfig(
  requesterNodeId: Int,
  completerNodeId: Int,
  probeSource: Int,
  readMemAttr: Int,
  eventAllocate: Boolean,
  refillLookahead: Boolean = false,
  // Set only for a requester whose AcquirePerm always overwrites the entire line.
  fullLineAcquirePerm: Boolean = false
)

/** Two-input stable round-robin over whole messages.
  *
  * The selected producer is registered as soon as it offers a message and is
  * then held, so a stalled output keeps one producer and one message on the
  * wire instead of re-arbitrating. Only the selected producer sees ready, and
  * the round-robin pointer advances only when the selected message is complete
  * and accepted, as named by the complete predicate. A two-input round robin
  * only needs the inverted selection.
  */
class TlCompactChiMessageArbiter[T <: Data](gen: T, complete: T => Bool) extends Module {
  val io = IO(new Bundle {
    val in0 = Flipped(Decoupled(gen))
    val in1 = Flipped(Decoupled(gen))
    val out = Decoupled(gen)
  })

  val locked = RegInit(false.B)
  val lockedSel = RegInit(0.U(1.W))
  val rr = RegInit(0.U(1.W))

  val offered = io.in0.valid || io.in1.valid
  // Prefer the only offered input, and the round-robin order when both are.
  val arbSel = Mux(io.in0.valid && (!io.in1.valid || rr === 0.U), 0.U(1.W), 1.U(1.W))
  val sel = Mux(locked, lockedSel, arbSel)
  val selectedValid = Mux(sel === 0.U, io.in0.valid, io.in1.valid)

  // valid and bits never depend on out.ready, so no combinational loop reaches
  // an input producer.
  io.out.valid := selectedValid
  io.out.bits := Mux(sel === 0.U, io.in0.bits, io.in1.bits)
  io.in0.ready := io.out.ready && sel === 0.U
  io.in1.ready := io.out.ready && sel === 1.U

  val completing = io.out.valid && io.out.ready && complete(io.out.bits)
  when(completing) {
    locked := false.B
    rr := !sel
  }.elsewhen(!locked && offered) {
    locked := true.B
    lockedSel := sel
  }
}

/** Full Compact CHI requester envelope around the existing TlUpstreamPort.
  *
  * The port keeps its own TileLink adapters, bridges, refill scoreboard,
  * demultiplexer and serial invalidating Probe; this module adds only the CHI
  * envelope: the complete REQ, EVT, RSP and DAT flits, the configured node
  * identity and the receive-side node and error checks. It stores nothing, so
  * the only new state is the selection of the three two-input arbiters.
  *
  * Node profile. One Compact CHI completer is addressed by every request and
  * answered by every accepted completion; there is no address-based home
  * selection here. The requester node, the completer node and the TileLink B
  * routing source come from the explicit configuration, never from a TileLink
  * source. A TileLink A source is a refill scoreboard key and is never placed
  * in SrcID.
  *
  * Alias. A request carries io.aAlias as its TagAlias. The A handshake and the
  * refillChi handshake of the existing path are the same cycle, so the alias
  * presented with a request is the alias of exactly that REQ flit. The alias is
  * therefore a sideband paired with A: the caller must hold it together with
  * the presented A fields while A is stalled, exactly like the other A fields.
  * No second transaction table is needed. A future XiangShan shim must extract
  * the real AliasKey and drive it here; tying aAlias to zero is not valid for a
  * coherent DCache.
  *
  * TraceTag. Every request, event, CompAck and CopyBackWrData this endpoint
  * originates carries TraceTag false, and a downstream response is accepted
  * only when it carries TraceTag false, because this profile never sets it on a
  * request. An incoming snoop keeps its own TraceTag unchanged and the Probe
  * echoes it into its SnpResp/SnpRespData.
  *
  * Expected data. expCompData is asserted only for ReadUnique, whose completion
  * may otherwise be a dataless Comp that the D path cannot turn into the
  * requested line. A ReadShared already returns CompData by definition, and a
  * transient ReadOnce is a data read, so neither needs the flag. expCompStash,
  * excl, ns and WayValid stay false and Way stays zero.
  *
  * Receive checks. An RSP flit is consumed only when it comes from the
  * configured completer to the configured requester, carries Comp, DBIDResp or
  * CompDBIDResp, reports NoError and has TraceTag false. A DAT flit is consumed
  * only from the same pair with CompData, NoError and TraceTag false. A snoop
  * is consumed from that pair with its fields untouched, whatever its TraceTag.
  * Every other presented flit keeps ready low and raises its badRx diagnostic;
  * an error or a foreign node is never converted into a successful TileLink
  * response. The port's own refill/demultiplex state and Probe rules still
  * decide whether an accepted flit completes a tracked transaction.
  *
  * Transmit arbitration. EVT, TXRSP and TXDAT each carry two producers that the
  * port keeps separate. Each pair is arbitrated as whole messages by the local
  * stable round robin: one producer is held through backpressure and only the
  * completed message advances the pointer. Probe replies keep their full fields,
  * and the TileLink CompAck and CopyBackWrData are completed from the configured
  * nodes. TXDAT holds its producer until that producer's DataID 1 beat is
  * accepted, so two DataID-0/1 packets never interleave; both existing
  * producers emit DataID 0 before DataID 1 for the one-bit DataID of this
  * profile. No data is buffered here: each producer already holds its own
  * message.
  */
class TlCompactChiEndpoint(
  c: CompactChiParams,
  wayBits: Int,
  config: TlCompactChiEndpointConfig,
  sourceBits: Int = 6,
  addressBits: Int = 48,
  refillEntries: Int = 4,
  evictEntries: Int = 4,
  idBase: Int = 4,
  aliasBits: Int = 1
) extends Module {
  require(wayBits >= 0, "Compact CHI Way width cannot be negative")
  require(config.requesterNodeId >= 0 && config.requesterNodeId < (1 << c.upstreamNodeIdBits),
    "requester node ID must fit UpstreamNodeID")
  require(config.completerNodeId >= 0 && config.completerNodeId < (1 << c.downstreamNodeIdBits),
    "completer node ID must fit DownstreamNodeID")
  require(config.probeSource >= 0 && config.probeSource < (1 << sourceBits),
    "Probe TileLink source must fit the A source width")
  require(config.readMemAttr >= 0 && config.readMemAttr < (1 << 4),
    "REQ MemAttr is a four-bit field")

  // The IO field named c would otherwise shadow the parameter inside the
  // bundle constructors, which is a recursive value. Name the parameters.
  private val params = c

  val io = IO(new Bundle {
    val a = Flipped(Decoupled(new TlUpstreamAReq(sourceBits, addressBits)))
    /** Sideband TagAlias of the A message presented in the same cycle. */
    val aAlias = Input(UInt(params.tagAliasBits.W))
    val c = Flipped(Decoupled(new TlUpstreamCReq(params, sourceBits, addressBits)))
    val d = Decoupled(new TlUpstreamDResp(params, sourceBits))
    val refillHint = Option.when(config.refillLookahead)(Output(Valid(new TlRefillHint(sourceBits))))
    val keywordSources = Option.when(config.refillLookahead)(Input(UInt((1 << sourceBits).W)))
    val e = Flipped(Decoupled(new TlUpstreamEReq(params)))
    val b = Decoupled(new TlProbeB(params, sourceBits))
    val chi = new CompactChiRequesterIO(params, wayBits)

    val unsupportedA = Output(Bool())
    val unsupportedC = Output(Bool())
    val unsupportedSnoop = Output(Bool())
    val badRxRsp = Output(Bool())
    val badRxDat = Output(Bool())
    val badRxSnp = Output(Bool())
  })

  val port = Module(new TlUpstreamPort(c, sourceBits, addressBits, refillEntries, evictEntries, idBase,
    aliasBits, config.refillLookahead, config.fullLineAcquirePerm))
  io.refillHint.foreach(_ := port.io.refillHint.get)
  port.io.keywordSources.foreach(_ := io.keywordSources.get)

  private val requesterId = config.requesterNodeId.U(c.upstreamNodeIdBits.W)
  private val completerId = config.completerNodeId.U(c.downstreamNodeIdBits.W)

  // ---- selected TileLink seams, unchanged ----
  port.io.a.valid := io.a.valid
  port.io.a.bits := io.a.bits
  io.a.ready := port.io.a.ready

  port.io.c.valid := io.c.valid
  port.io.c.bits := io.c.bits
  io.c.ready := port.io.c.ready

  io.d.valid := port.io.d.valid
  io.d.bits := port.io.d.bits
  port.io.d.ready := io.d.ready

  port.io.e.valid := io.e.valid
  port.io.e.bits := io.e.bits
  io.e.ready := port.io.e.ready

  io.b.valid := port.io.b.valid
  io.b.bits := port.io.b.bits
  port.io.b.ready := io.b.ready

  io.unsupportedA := port.io.unsupportedA
  io.unsupportedC := port.io.unsupportedC
  io.unsupportedSnoop := port.io.unsupportedSnoop
  port.io.probeSource := config.probeSource.U(sourceBits.W)

  // ---- REQ ----
  // The refill table's acceptance is the REQ handshake, so valid and ready are
  // exactly the port's, and the alias of this cycle belongs to this flit.
  io.chi.req.valid := port.io.refillChi.valid
  port.io.refillChi.ready := io.chi.req.ready
  io.chi.req.bits.txnID := port.io.refillChi.bits.txnID
  io.chi.req.bits.srcID := requesterId
  io.chi.req.bits.tgtID := completerId
  io.chi.req.bits.opcode := port.io.refillChi.bits.opcode
  io.chi.req.bits.size := port.io.refillChi.bits.size
  io.chi.req.bits.addr := port.io.refillChi.bits.addr
  io.chi.req.bits.tagAlias := io.aAlias
  io.chi.req.bits.ns := false.B
  io.chi.req.bits.order := 0.U
  io.chi.req.bits.memAttr := config.readMemAttr.U(4.W)
  io.chi.req.bits.excl := false.B
  // Only ReadUnique may otherwise complete with a dataless Comp.
  io.chi.req.bits.expCompData := port.io.refillChi.bits.opcode === CompactChiOpcode.Req.ReadUnique
  io.chi.req.bits.expCompStash := false.B
  io.chi.req.bits.wayValid := false.B
  io.chi.req.bits.way := 0.U
  io.chi.req.bits.traceTag := false.B

  // ---- EVT ----
  val evictEvt = Wire(new CompactChiEvtFlit(c, wayBits))
  evictEvt.txnID := port.io.evictChi.bits.txnID
  evictEvt.srcID := requesterId
  evictEvt.tgtID := completerId
  evictEvt.opcode := port.io.evictChi.bits.opcode
  evictEvt.addr := port.io.evictChi.bits.addr
  evictEvt.ns := false.B
  evictEvt.memAttr := config.eventAllocate.B
  evictEvt.wayValid := false.B
  evictEvt.way := 0.U
  evictEvt.traceTag := false.B

  val wbEvt = Wire(new CompactChiEvtFlit(c, wayBits))
  wbEvt.txnID := port.io.wbChi.bits.txnID
  wbEvt.srcID := requesterId
  wbEvt.tgtID := completerId
  wbEvt.opcode := port.io.wbChi.bits.opcode
  wbEvt.addr := port.io.wbChi.bits.addr
  wbEvt.ns := false.B
  wbEvt.memAttr := config.eventAllocate.B
  wbEvt.wayValid := false.B
  wbEvt.way := 0.U
  wbEvt.traceTag := false.B

  val evtArb = Module(new TlCompactChiMessageArbiter(new CompactChiEvtFlit(c, wayBits),
    (_: CompactChiEvtFlit) => true.B))
  evtArb.io.in0.valid := port.io.evictChi.valid
  evtArb.io.in0.bits := evictEvt
  port.io.evictChi.ready := evtArb.io.in0.ready
  evtArb.io.in1.valid := port.io.wbChi.valid
  evtArb.io.in1.bits := wbEvt
  port.io.wbChi.ready := evtArb.io.in1.ready
  io.chi.evt.valid := evtArb.io.out.valid
  io.chi.evt.bits := evtArb.io.out.bits
  evtArb.io.out.ready := io.chi.evt.ready

  // ---- TXRSP ----
  val compAckRsp = Wire(new CompactChiUpRspFlit(c))
  compAckRsp.txnID := port.io.compAck.bits.txnID
  compAckRsp.srcID := requesterId
  compAckRsp.tgtID := completerId
  compAckRsp.opcode := port.io.compAck.bits.opcode
  compAckRsp.respErr := CompactChiRespErr.NoError
  compAckRsp.resp := 0.U
  compAckRsp.traceTag := false.B

  val rspArb = Module(new TlCompactChiMessageArbiter(new CompactChiUpRspFlit(c),
    (_: CompactChiUpRspFlit) => true.B))
  // A Probe reply is already a complete SnpResp for the originating snoop.
  rspArb.io.in0.valid := port.io.probeRsp.valid
  rspArb.io.in0.bits := port.io.probeRsp.bits
  port.io.probeRsp.ready := rspArb.io.in0.ready
  rspArb.io.in1.valid := port.io.compAck.valid
  rspArb.io.in1.bits := compAckRsp
  port.io.compAck.ready := rspArb.io.in1.ready
  io.chi.txRsp.valid := rspArb.io.out.valid
  io.chi.txRsp.bits := rspArb.io.out.bits
  rspArb.io.out.ready := io.chi.txRsp.ready

  // ---- TXDAT ----
  val copyBackDat = Wire(new CompactChiUpDatFlit(c))
  copyBackDat.txnID := port.io.wbDatOut.bits.txnID
  copyBackDat.srcID := requesterId
  copyBackDat.tgtID := completerId
  copyBackDat.opcode := port.io.wbDatOut.bits.opcode
  copyBackDat.respErr := port.io.wbDatOut.bits.respErr
  copyBackDat.resp := port.io.wbDatOut.bits.resp
  copyBackDat.dataID := port.io.wbDatOut.bits.dataId
  copyBackDat.data := port.io.wbDatOut.bits.data
  copyBackDat.byteEnable := port.io.wbDatOut.bits.byteEnable
  copyBackDat.traceTag := false.B

  // Both producers emit DataID 0 and then DataID 1, so only the second beat
  // completes a message and only then may the other producer be selected.
  val datArb = Module(new TlCompactChiMessageArbiter(new CompactChiUpDatFlit(c),
    (bits: CompactChiUpDatFlit) => bits.dataID === 1.U))
  // A Probe data reply keeps the snoop's own reservation, nodes and TraceTag.
  datArb.io.in0.valid := port.io.probeDat.valid
  datArb.io.in0.bits := port.io.probeDat.bits
  port.io.probeDat.ready := datArb.io.in0.ready
  datArb.io.in1.valid := port.io.wbDatOut.valid
  datArb.io.in1.bits := copyBackDat
  port.io.wbDatOut.ready := datArb.io.in1.ready
  io.chi.txDat.valid := datArb.io.out.valid
  io.chi.txDat.bits := datArb.io.out.bits
  datArb.io.out.ready := io.chi.txDat.ready

  // ---- RX RSP ----
  private val rxRspFromCompleter = io.chi.rxRsp.bits.srcID === completerId &&
    io.chi.rxRsp.bits.tgtID === requesterId
  private val rxRspOpcodeSupported = io.chi.rxRsp.bits.opcode === CompactChiOpcode.Rsp.Comp ||
    io.chi.rxRsp.bits.opcode === CompactChiOpcode.Rsp.DBIDResp ||
    io.chi.rxRsp.bits.opcode === CompactChiOpcode.Rsp.CompDBIDResp
  // This profile never sets TraceTag on a request, so a completion that echoes
  // it must carry TraceTag false.
  private val rxRspSupported = rxRspFromCompleter && rxRspOpcodeSupported &&
    io.chi.rxRsp.bits.respErr === CompactChiRespErr.NoError &&
    !io.chi.rxRsp.bits.traceTag

  port.io.rsp.valid := io.chi.rxRsp.valid && rxRspSupported
  port.io.rsp.bits.rspOpcode := io.chi.rxRsp.bits.opcode
  port.io.rsp.bits.txnID := io.chi.rxRsp.bits.txnID
  port.io.rsp.bits.dbid := io.chi.rxRsp.bits.dbID
  port.io.rsp.bits.resp := io.chi.rxRsp.bits.resp
  // An unsupported or foreign flit is refused here and never reaches the port.
  io.chi.rxRsp.ready := port.io.rsp.ready && rxRspSupported
  io.badRxRsp := io.chi.rxRsp.valid && !rxRspSupported

  // ---- RX DAT ----
  private val rxDatFromCompleter = io.chi.rxDat.bits.srcID === completerId &&
    io.chi.rxDat.bits.tgtID === requesterId
  private val rxDatSupported = rxDatFromCompleter &&
    io.chi.rxDat.bits.opcode === CompactChiOpcode.Dat.CompData &&
    io.chi.rxDat.bits.respErr === CompactChiRespErr.NoError &&
    !io.chi.rxDat.bits.traceTag

  port.io.refillDat.valid := io.chi.rxDat.valid && rxDatSupported
  port.io.refillDat.bits.datOpcode := io.chi.rxDat.bits.opcode
  port.io.refillDat.bits.resp := io.chi.rxDat.bits.resp
  // The port's DataID container is one bit wider so an illegal value is
  // refused instead of truncated; this widening adds no information.
  port.io.refillDat.bits.dataId := io.chi.rxDat.bits.dataID.pad(c.dataIdBits + 1)
  port.io.refillDat.bits.data := io.chi.rxDat.bits.data
  port.io.refillDat.bits.txnID := io.chi.rxDat.bits.txnID
  port.io.refillDat.bits.dbid := io.chi.rxDat.bits.dbID
  io.chi.rxDat.ready := port.io.refillDat.ready && rxDatSupported
  io.badRxDat := io.chi.rxDat.valid && !rxDatSupported

  // ---- RX SNP ----
  private val rxSnpFromCompleter = io.chi.rxSnp.bits.srcID === completerId &&
    io.chi.rxSnp.bits.tgtID === requesterId

  // The snoop fields, including TraceTag, reach the Probe unchanged; ns and
  // address support stay that child's own rule.
  port.io.snoop.valid := io.chi.rxSnp.valid && rxSnpFromCompleter
  port.io.snoop.bits := io.chi.rxSnp.bits
  io.chi.rxSnp.ready := port.io.snoop.ready && rxSnpFromCompleter
  io.badRxSnp := io.chi.rxSnp.valid && !rxSnpFromCompleter
}

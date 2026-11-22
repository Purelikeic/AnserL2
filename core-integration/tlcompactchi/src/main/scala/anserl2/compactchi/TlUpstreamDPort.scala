package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, MuxCase, PriorityEncoder, Valid}

/** Selected TileLink D-channel fields at the upstream refill boundary.
  *
  * This is not the full TLBundleD and does not provide complete TileLink
  * compatibility. It carries the fields needed to return a refill GrantData, a
  * Get AccessAckData or a dataless Grant/ReleaseAck: opcode, param, size,
  * source, sink, data, denied and corrupt. The TileLink user and echo fields
  * are outside this cut. DataID
  * is deliberately absent: a real TL D message carries no DataID, and the D
  * sequence position selects the stored line beat.
  *
  * The sink is the current refill scoreboard index. Its width follows the
  * existing txnID container; the final negotiated source/sink widths belong to
  * the future XiangShan shim.
  */
class TlUpstreamDResp(c: CompactChiParams, sourceBits: Int) extends Bundle {
  require(c.dataBits == 256)
  require(sourceBits >= 1)

  val opcode = UInt(4.W)
  val param = UInt(2.W)
  val size = UInt(3.W)
  val source = UInt(sourceBits.W)
  val sink = UInt(c.txnIdBits.W)
  val data = UInt(c.dataBits.W)
  val denied = Bool()
  val corrupt = Bool()
}

class TlRefillHint(sourceBits: Int) extends Bundle {
  val source = UInt(sourceBits.W)
  val keyword = Bool()
}

/** Selected-field TileLink D adapter for the supported refill responses.
  *
  * The module owns a small bank of per-sink refill contexts, one for each
  * existing refill scoreboard index. A GrantData (Acquire) or AccessAckData
  * (transient Get) line is buffered, two 256-bit beats per sink, and a line is
  * offered only after both beats are registered. The first and second DataID
  * may arrive in either order; the D output always presents DataID 0 before
  * DataID 1. Both stored beats and the header remain reserved until the second
  * D handshake, so an early GrantAck after the first D beat cannot make the
  * adapter forget the remaining beat.
  *
  * Only an accepted GrantData (opcode 5, clean param 0/1, size 6 and an
  * in-range sink) or AccessAckData (opcode 1, param 0, size 6 and an in-range
  * sink) is stored. A second beat must match the first beat's full header,
  * including its opcode; a duplicate DataID, a third beat or conflicting
  * metadata leaves the input ready low and does not overwrite the stored
  * context. The stored opcode becomes the D opcode of the complete line, and
  * an AccessAckData line drives D.sink to 0 because TileLink leaves that field
  * unused for it. Refill data readiness is the bank's ability to store the
  * presented beat, not the D output arbitration: a complete line may be
  * assembled while another response is stalled, and the stalled response keeps
  * its selection.
  *
  * Dataless Grant, evictAck and writebackAck are direct responses. A simple
  * round-robin chooses between the four response groups and advances only when
  * a complete D message handshakes (the second beat for GrantData). Once an
  * output is offered, its group and selected data sink are held while d.ready
  * is low; the data group is additionally held across the two D beats.
  * At most one direct input is ready, and only when its selected D can
  * handshake.
  *
  * This cut has no Probe/error path and no general error conversion. It assumes
  * no errors: every emitted denied and corrupt is false. Rejected internal
  * inputs stay ready-low; there is no unsupported diagnostic. It also does not
  * free any refill entry or edit a scoreboard.
  */
class TlUpstreamDPort(
  c: CompactChiParams,
  sourceBits: Int = 6,
  refillEntries: Int = 4,
  refillLookahead: Boolean = false
) extends Module {
  require(c.dataBits == 256)
  require(c.dataIdBits == 1)
  require(sourceBits >= 1)
  require(refillEntries >= 1 && refillEntries <= (1 << c.txnIdBits))
  require(!refillLookahead || sourceBits <= 10)

  val io = IO(new Bundle {
    val grantData = Flipped(Decoupled(new TlRefillGrantOut(c, sourceBits)))
    val grant = Flipped(Decoupled(new TlRefillCompGrantOut(c, sourceBits)))
    val evictAck = Flipped(Decoupled(new TlEvictAckOut(sourceBits)))
    val writebackAck = Flipped(Decoupled(new TlEvictAckOut(sourceBits)))
    val d = Decoupled(new TlUpstreamDResp(c, sourceBits))
    val refillHint = Option.when(refillLookahead)(Output(Valid(new TlRefillHint(sourceBits))))
    val keywordSources = Option.when(refillLookahead)(Input(UInt((1 << sourceBits).W)))
  })

  private val groupData = 0
  private val groupGrant = 1
  private val groupEvictAck = 2
  private val groupWritebackAck = 3
  private val accessAckDataD = TlCompactChiMap.D.AccessAckData.U(3.W)
  private val grantD = 4.U(4.W)
  private val releaseAckD = 6.U(4.W)
  private val lineSize = 6.U

  // Per-sink stored beats and the shared header of the partial or complete
  // line. The second beat may arrive before the first, so the two beat-valid
  // bits are independent until the second D handshake retires both.
  val beat0Valid = RegInit(VecInit(Seq.fill(refillEntries)(false.B)))
  val beat1Valid = RegInit(VecInit(Seq.fill(refillEntries)(false.B)))
  val beat0Data = RegInit(VecInit(Seq.fill(refillEntries)(0.U(c.dataBits.W))))
  val beat1Data = RegInit(VecInit(Seq.fill(refillEntries)(0.U(c.dataBits.W))))
  val headerOpcode = RegInit(VecInit(Seq.fill(refillEntries)(0.U(3.W))))
  val headerParam = RegInit(VecInit(Seq.fill(refillEntries)(0.U(3.W))))
  val headerSize = RegInit(VecInit(Seq.fill(refillEntries)(0.U(3.W))))
  val headerSource = RegInit(VecInit(Seq.fill(refillEntries)(0.U(sourceBits.W))))

  // The output selection is registered only while an offered message is
  // stalled, or while a GrantData line is between its two D beats. The
  // registered Grant lock also gates the GrantData bank below.
  val lockValid = RegInit(false.B)
  val lockedGroup = RegInit(0.U(2.W))
  val lockedSink = RegInit(0.U(c.txnIdBits.W))
  val dataFirstSent = RegInit(false.B)
  val rr = RegInit(0.U(2.W))

  // Refill data bank acceptance. Illegal opcode/param/size/sink and duplicate
  // DataIDs or conflicting continuation headers all keep ready low. With the
  // required 256-bit data width the DataID is one bit, so both encodings are
  // legal and a duplicate is the only DataID rejection here.
  val inData0 = io.grantData.bits.dataId === 0.U
  val inData1 = io.grantData.bits.dataId === 1.U
  // GrantData carries a clean or shared capability, so param 0 and 1 are both
  // legal. AccessAckData is a transient read with no capability, so its only
  // legal param is 0.
  val grantDataHeader =
    (io.grantData.bits.opcode === TlCompactChiMap.D.GrantData.U &&
      (io.grantData.bits.param === 0.U || io.grantData.bits.param === 1.U)) ||
      (io.grantData.bits.opcode === TlCompactChiMap.D.AccessAckData.U &&
        io.grantData.bits.param === 0.U)
  val grantDataLegal = grantDataHeader &&
    io.grantData.bits.size === lineSize &&
    io.grantData.bits.sink < refillEntries.U &&
    (inData0 || inData1)

  val sinkMatches = VecInit((0 until refillEntries).map(i => io.grantData.bits.sink === i.U))
  val contextEmpty = VecInit((0 until refillEntries).map(i => !beat0Valid(i) && !beat1Valid(i)))
  val oneStored = VecInit((0 until refillEntries).map(i => beat0Valid(i) ^ beat1Valid(i)))
  val idFree = VecInit((0 until refillEntries).map(i =>
    Mux(inData0, !beat0Valid(i), Mux(inData1, !beat1Valid(i), false.B))))
  val headerMatches = VecInit((0 until refillEntries).map(i =>
    headerOpcode(i) === io.grantData.bits.opcode &&
      headerParam(i) === io.grantData.bits.param &&
      headerSize(i) === io.grantData.bits.size &&
      headerSource(i) === io.grantData.bits.source))
  val canStoreHere = VecInit((0 until refillEntries).map(i =>
    idFree(i) && (contextEmpty(i) || (oneStored(i) && headerMatches(i)))))
  val canStore = grantDataLegal &&
    VecInit((0 until refillEntries).map(i => sinkMatches(i) && canStoreHere(i))).asUInt.orR

  // Refill data normally fills the bank independently of D arbitration. The one
  // exception is a registered lock that owns a dataless Grant: accepting a beat
  // in that state makes the real refill bridge withdraw its Comp Grant in the
  // same cycle, which would drop the locked D.valid. Gate only on the
  // registered lock, including its handshake cycle, never on d.ready or the
  // current direct fire, so no combinational path from the direct response
  // reaches the refill bridge.
  val grantLocked = lockValid && lockedGroup === groupGrant.U
  io.grantData.ready := canStore && !grantLocked

  when(io.grantData.fire) {
    for (i <- 0 until refillEntries) {
      when(sinkMatches(i)) {
        when(inData0) {
          beat0Valid(i) := true.B
          beat0Data(i) := io.grantData.bits.data
        }.elsewhen(inData1) {
          beat1Valid(i) := true.B
          beat1Data(i) := io.grantData.bits.data
        }
        // Both beats of a supported line carry this same header.
        headerOpcode(i) := io.grantData.bits.opcode
        headerParam(i) := io.grantData.bits.param
        headerSize(i) := io.grantData.bits.size
        headerSource(i) := io.grantData.bits.source
      }
    }
  }

  val complete = VecInit((0 until refillEntries).map(i => beat0Valid(i) && beat1Valid(i)))
  val anyComplete = complete.asUInt.orR
  val lowestComplete =
    if (refillEntries == 1) 0.U(c.txnIdBits.W)
    else PriorityEncoder(complete).pad(c.txnIdBits)

  val grantLegal = io.grant.bits.opcode === TlCompactChiMap.D.Grant.U &&
    (io.grant.bits.param === 0.U || io.grant.bits.param === 1.U) &&
    io.grant.bits.size === lineSize &&
    io.grant.bits.sink < refillEntries.U
  val evictAckLegal = io.evictAck.bits.opcode === TlCompactChiMap.D.ReleaseAck.U
  val writebackAckLegal = io.writebackAck.bits.opcode === TlCompactChiMap.D.ReleaseAck.U

  val candData = anyComplete
  val candGrant = io.grant.valid && grantLegal
  val candEvictAck = io.evictAck.valid && evictAckLegal
  val candWritebackAck = io.writebackAck.valid && writebackAckLegal
  val candidates = VecInit(candData, candGrant, candEvictAck, candWritebackAck)
  val rotated = VecInit((0 until 4).map(k => candidates((rr +& k.U)(1, 0))))
  val candidateAny = rotated.asUInt.orR
  val rrGroup = (rr +& PriorityEncoder(rotated))(1, 0)
  val arbGroup = Mux(candidateAny, rrGroup, rr)
  val reserved = if (refillLookahead) RegInit(false.B) else false.B
  val reservedSink = if (refillLookahead) RegInit(0.U(c.txnIdBits.W)) else 0.U(c.txnIdBits.W)
  val selectedGroup = Mux(lockValid, lockedGroup, Mux(reserved, groupData.U, arbGroup))

  val selectedDataSink = Mux(lockValid && lockedGroup === groupData.U, lockedSink,
    Mux(reserved, reservedSink, lowestComplete))
  val selectedSinkComplete = VecInit((0 until refillEntries).map(i =>
    selectedDataSink === i.U && complete(i))).asUInt.orR

  val selectedBeat0 = MuxCase(0.U(c.dataBits.W), (0 until refillEntries).map(i =>
    (selectedDataSink === i.U) -> beat0Data(i)))
  val selectedBeat1 = MuxCase(0.U(c.dataBits.W), (0 until refillEntries).map(i =>
    (selectedDataSink === i.U) -> beat1Data(i)))
  val selectedParam = MuxCase(0.U(3.W), (0 until refillEntries).map(i =>
    (selectedDataSink === i.U) -> headerParam(i)))
  val selectedSize = MuxCase(0.U(3.W), (0 until refillEntries).map(i =>
    (selectedDataSink === i.U) -> headerSize(i)))
  val selectedSource = MuxCase(0.U(sourceBits.W), (0 until refillEntries).map(i =>
    (selectedDataSink === i.U) -> headerSource(i)))
  val selectedOpcode = MuxCase(0.U(TlCompactChiMap.D.opcodeBits.W), (0 until refillEntries).map(i =>
    (selectedDataSink === i.U) -> headerOpcode(i)))

  val dataOutput = selectedGroup === groupData.U && selectedSinkComplete
  val grantOutput = selectedGroup === groupGrant.U && candGrant
  val evictAckOutput = selectedGroup === groupEvictAck.U && candEvictAck
  val writebackAckOutput = selectedGroup === groupWritebackAck.U && candWritebackAck

  val dBits = Wire(new TlUpstreamDResp(c, sourceBits))
  dBits := 0.U.asTypeOf(dBits)
  // This cut has no error path; every D response is a no-error response.
  dBits.denied := false.B
  dBits.corrupt := false.B
  when(dataOutput) {
    // The stored opcode distinguishes a GrantData line from the AccessAckData
    // of a Get. An AccessAckData leaves D.sink unused, so it is driven low.
    dBits.opcode := selectedOpcode
    dBits.param := selectedParam(1, 0)
    dBits.size := selectedSize
    dBits.source := selectedSource
    dBits.sink := Mux(selectedOpcode === accessAckDataD, 0.U, selectedDataSink)
    val keyword = selectedOpcode === TlCompactChiMap.D.GrantData.U &&
      io.keywordSources.map(_(selectedSource)).getOrElse(false.B)
    dBits.data := Mux(dataFirstSent ^ keyword, selectedBeat1, selectedBeat0)
  }.elsewhen(grantOutput) {
    dBits.opcode := grantD
    dBits.param := io.grant.bits.param(1, 0)
    dBits.size := lineSize
    dBits.source := io.grant.bits.source
    dBits.sink := io.grant.bits.sink
  }.elsewhen(evictAckOutput) {
    dBits.opcode := releaseAckD
    dBits.size := lineSize
    dBits.source := io.evictAck.bits.source
  }.elsewhen(writebackAckOutput) {
    dBits.opcode := releaseAckD
    dBits.size := lineSize
    dBits.source := io.writebackAck.bits.source
  }

  io.d.valid := dataOutput || grantOutput || evictAckOutput || writebackAckOutput
  io.d.bits := dBits

  // Direct responses are consumed only when the selected D message can
  // handshake. GrantData is a buffered input and uses io.grantData.ready above.
  io.grant.ready := grantOutput && io.d.ready
  io.evictAck.ready := evictAckOutput && io.d.ready
  io.writebackAck.ready := writebackAckOutput && io.d.ready

  val dFire = io.d.valid && io.d.ready
  val dataFire = dFire && dataOutput
  val dataFirstHandshake = dataFire && !dataFirstSent
  val dataSecondHandshake = dataFire && dataFirstSent
  val directHandshake = dFire && !dataOutput
  val offeredStalled = io.d.valid && !io.d.ready

  io.refillHint.foreach { hint =>
    // Reserve a complete GrantData behind the current first beat. The
    // intervening second beat provides a two-cycle lead at full D throughput.
    val next = VecInit((0 until refillEntries).map(i => complete(i) && i.U =/= selectedDataSink &&
      headerOpcode(i) === TlCompactChiMap.D.GrantData.U))
    val nextSink = if (refillEntries == 1) 0.U else PriorityEncoder(next)
    hint.valid := dataFirstHandshake && next.asUInt.orR && !(candGrant || candEvictAck || candWritebackAck)
    hint.bits.source := MuxCase(0.U, headerSource.zipWithIndex.map { case (source, i) => (nextSink === i.U) -> source })
    hint.bits.keyword := io.keywordSources.get(hint.bits.source)
    when(dataFirstHandshake) { reserved := false.B }
    when(hint.valid) {
      reserved := true.B
      reservedSink := nextSink
    }
  }

  when(dataSecondHandshake) {
    // Retire both stored beats only after the second D handshake. A new beat
    // presented in this cycle still sees both valid bits and is refused.
    lockValid := false.B
    dataFirstSent := false.B
    for (i <- 0 until refillEntries) {
      when(selectedDataSink === i.U) {
        beat0Valid(i) := false.B
        beat1Valid(i) := false.B
      }
    }
  }.elsewhen(dataFirstHandshake) {
    lockValid := true.B
    lockedGroup := groupData.U
    lockedSink := selectedDataSink
    dataFirstSent := true.B
  }.elsewhen(directHandshake) {
    lockValid := false.B
  }.elsewhen(offeredStalled) {
    lockValid := true.B
    lockedGroup := selectedGroup
    lockedSink := selectedDataSink
  }

  when(directHandshake || dataSecondHandshake) {
    rr := (selectedGroup + 1.U)(1, 0)
  }
}

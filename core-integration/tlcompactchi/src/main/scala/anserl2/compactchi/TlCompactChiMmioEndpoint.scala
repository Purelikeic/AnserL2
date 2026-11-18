package anserl2.compactchi

import chisel3._
import chisel3.util._

/** Selected uncached TileLink A request. The Core-side wrapper supplies the
  * PMA/PBMT-derived MemAttr and Order values; this module does not guess them.
  */
class TlCompactChiMmioAReq(c: CompactChiParams, sourceBits: Int, addressBits: Int) extends Bundle {
  val opcode = UInt(2.W) // 0=Get, 1=PutFullData, 2=PutPartialData
  val size = UInt(c.sizeBits.W)
  val source = UInt(sourceBits.W)
  val address = UInt(addressBits.W)
  val data = UInt(c.dataBits.W)
  val byteEnable = UInt(c.byteEnableBits.W)
  val memAttr = UInt(4.W)
  val order = UInt(2.W)
  val corrupt = Bool()
}

class TlCompactChiMmioDResp(c: CompactChiParams, sourceBits: Int) extends Bundle {
  val opcode = UInt(2.W) // 0=AccessAck, 1=AccessAckData
  val size = UInt(c.sizeBits.W)
  val source = UInt(sourceBits.W)
  val data = UInt(c.dataBits.W)
  val denied = Bool()
  val corrupt = Bool()
}

/**
  * Compact CHI NoSnp requester for the AnserL2 MMIOBridge.
  *
  * It keeps one context per local entry. Compact CHI TxnID is the entry ID;
  * the original TileLink source is retained until the final D response.
  * Retry/P-Credit is intentionally below this boundary and is handled by the
  * AnserL2 MMIOBridge and its downstream owner controller.
  */
class TlCompactChiMmioEndpoint(
  c: CompactChiParams,
  wayBits: Int,
  sourceBits: Int,
  addressBits: Int,
  entries: Int = 16,
  requesterNodeId: Int = 3,
  completerNodeId: Int = 1
) extends Module {
  require(entries > 0 && (entries & (entries - 1)) == 0)
  require(c.dataBits == 256 && c.dataIdBits == 1,
    "MMIO endpoint requires the current 256-bit, two-beat Compact CHI profile")
  require(c.txnIdBits >= log2Ceil(entries))
  require(requesterNodeId >= 0 && requesterNodeId < (1 << c.upstreamNodeIdBits))
  require(completerNodeId >= 0 && completerNodeId < (1 << c.downstreamNodeIdBits))

  private val idBits = math.max(1, log2Ceil(entries))
  private val dataBytes = c.dataBits / 8
  private val sIdle :: sReq :: sRead :: sWriteDbid :: sWriteData :: sWriteComp :: Nil = Enum(6)

  val io = IO(new Bundle {
    val a = Flipped(Decoupled(new TlCompactChiMmioAReq(c, sourceBits, addressBits)))
    val d = Decoupled(new TlCompactChiMmioDResp(c, sourceBits))
    val chi = new CompactChiRequesterIO(c, wayBits)
    val busy = Output(Bool())
    val bad = Output(Bool())
  })

  val state = RegInit(VecInit(Seq.fill(entries)(sIdle)))
  val source = Reg(Vec(entries, UInt(sourceBits.W)))
  val size = Reg(Vec(entries, UInt(c.sizeBits.W)))
  val address = Reg(Vec(entries, UInt(addressBits.W)))
  val data = Reg(Vec(entries, UInt(c.dataBits.W)))
  val byteEnable = Reg(Vec(entries, UInt(c.byteEnableBits.W)))
  val memAttr = Reg(Vec(entries, UInt(4.W)))
  val order = Reg(Vec(entries, UInt(2.W)))
  val isWrite = Reg(Vec(entries, Bool()))
  val denied = RegInit(VecInit(Seq.fill(entries)(false.B)))
  val corrupt = RegInit(VecInit(Seq.fill(entries)(false.B)))
  val dbid = Reg(Vec(entries, UInt(c.dbidBits.W)))
  val data0 = Reg(Vec(entries, UInt(c.dataBits.W)))
  val data1 = Reg(Vec(entries, UInt(c.dataBits.W)))
  val dataMask = RegInit(VecInit(Seq.fill(entries)(0.U(2.W))))
  val completion = RegInit(VecInit(Seq.fill(entries)(false.B)))
  val dataSent = RegInit(VecInit(Seq.fill(entries)(false.B)))

  val free = VecInit(state.map(_ === sIdle))
  val alloc = PriorityEncoder(free)
  val allocReady = free.asUInt.orR && !io.a.bits.corrupt
  io.a.ready := allocReady
  when (io.a.fire) {
    val id = alloc
    state(id) := sReq
    source(id) := io.a.bits.source
    size(id) := io.a.bits.size
    address(id) := io.a.bits.address
    data(id) := io.a.bits.data
    byteEnable(id) := io.a.bits.byteEnable
    memAttr(id) := io.a.bits.memAttr
    order(id) := io.a.bits.order
    isWrite(id) := io.a.bits.opcode =/= 0.U
    denied(id) := io.a.bits.corrupt
    corrupt(id) := io.a.bits.corrupt
    dbid(id) := 0.U
    dataMask(id) := 0.U
    completion(id) := false.B
    dataSent(id) := false.B
  }

  val reqHeld = RegInit(false.B)
  val reqId = RegInit(0.U(idBits.W))
  val reqCandidates = VecInit(state.map(_ === sReq))
  val reqPick = PriorityEncoder(reqCandidates)
  val reqSel = Mux(reqHeld, reqId, reqPick)
  val reqValid = reqHeld || reqCandidates.asUInt.orR
  io.chi.req.valid := reqValid
  io.chi.req.bits := 0.U.asTypeOf(io.chi.req.bits)
  io.chi.req.bits.txnID := reqSel
  io.chi.req.bits.srcID := requesterNodeId.U
  io.chi.req.bits.tgtID := completerNodeId.U
  io.chi.req.bits.opcode := Mux(isWrite(reqSel),
    Mux(size(reqSel) === 6.U, CompactChiOpcode.Req.WriteNoSnpFull,
      CompactChiOpcode.Req.WriteNoSnpPtl),
    CompactChiOpcode.Req.ReadNoSnp)
  io.chi.req.bits.size := size(reqSel)
  io.chi.req.bits.addr := address(reqSel)
  io.chi.req.bits.memAttr := memAttr(reqSel)
  io.chi.req.bits.order := order(reqSel)
  io.chi.req.bits.expCompData := false.B
  io.chi.req.bits.expCompStash := false.B
  io.chi.req.bits.excl := false.B
  io.chi.req.bits.ns := false.B
  io.chi.req.bits.wayValid := false.B
  io.chi.req.bits.way := 0.U
  io.chi.req.bits.traceTag := false.B
  when (!reqHeld && reqValid && !io.chi.req.ready) {
    reqHeld := true.B
    reqId := reqSel
  }
  when (io.chi.req.fire) {
    reqHeld := false.B
    state(reqSel) := Mux(isWrite(reqSel), sWriteDbid, sRead)
  }

  val writeHeld = RegInit(false.B)
  val heldWriteId = RegInit(0.U(idBits.W))
  val writeCandidates = VecInit(state.map(_ === sWriteData))
  val writeId = Mux(writeHeld, heldWriteId, PriorityEncoder(writeCandidates))
  io.chi.txDat.valid := writeCandidates(writeId)
  when (!writeHeld && io.chi.txDat.valid && !io.chi.txDat.ready) {
    writeHeld := true.B
    heldWriteId := writeId
  }
  io.chi.txDat.bits := 0.U.asTypeOf(io.chi.txDat.bits)
  io.chi.txDat.bits.txnID := dbid(writeId)
  io.chi.txDat.bits.srcID := requesterNodeId.U
  io.chi.txDat.bits.tgtID := completerNodeId.U
  io.chi.txDat.bits.opcode := CompactChiOpcode.Dat.NonCopyBackWrData
  io.chi.txDat.bits.dataID := address(writeId)(5)
  io.chi.txDat.bits.data := data(writeId)
  io.chi.txDat.bits.byteEnable := byteEnable(writeId)
  io.chi.txDat.bits.traceTag := false.B
  when (io.chi.txDat.fire) {
    writeHeld := false.B
    dataSent(writeId) := true.B
    state(writeId) := sWriteComp
  }

  io.chi.txRsp.valid := false.B
  io.chi.txRsp.bits := 0.U.asTypeOf(io.chi.txRsp.bits)
  io.chi.evt.valid := false.B
  io.chi.evt.bits := 0.U.asTypeOf(io.chi.evt.bits)

  val rxRspValid = io.chi.rxRsp.valid && io.chi.rxRsp.bits.srcID === completerNodeId.U &&
    io.chi.rxRsp.bits.tgtID === requesterNodeId.U && io.chi.rxRsp.bits.txnID < entries.U
  io.chi.rxRsp.ready := rxRspValid
  when (io.chi.rxRsp.fire) {
    val id = io.chi.rxRsp.bits.txnID(idBits - 1, 0)
    when (io.chi.rxRsp.bits.opcode === CompactChiOpcode.Rsp.DBIDResp ||
      io.chi.rxRsp.bits.opcode === CompactChiOpcode.Rsp.CompDBIDResp) {
      dbid(id) := io.chi.rxRsp.bits.dbID
      state(id) := sWriteData
    }
    when (io.chi.rxRsp.bits.opcode === CompactChiOpcode.Rsp.Comp ||
      io.chi.rxRsp.bits.opcode === CompactChiOpcode.Rsp.CompDBIDResp) {
      val err = io.chi.rxRsp.bits.respErr
      when (err === CompactChiRespErr.NDERR || err === CompactChiRespErr.DERR) {
        denied(id) := true.B
      }
      completion(id) := true.B
    }
  }

  val rxDatValid = io.chi.rxDat.valid && io.chi.rxDat.bits.srcID === completerNodeId.U &&
    io.chi.rxDat.bits.tgtID === requesterNodeId.U && io.chi.rxDat.bits.txnID < entries.U
  io.chi.rxDat.ready := rxDatValid
  when (io.chi.rxDat.fire) {
    val id = io.chi.rxDat.bits.txnID(idBits - 1, 0)
    when (io.chi.rxDat.bits.dataID === 0.U) { data0(id) := io.chi.rxDat.bits.data }
      .otherwise { data1(id) := io.chi.rxDat.bits.data }
    dataMask(id) := dataMask(id) | UIntToOH(io.chi.rxDat.bits.dataID, 2)
    val err = io.chi.rxDat.bits.respErr
    when (err === CompactChiRespErr.NDERR) { denied(id) := true.B }
    when (err === CompactChiRespErr.NDERR || err === CompactChiRespErr.DERR) {
      corrupt(id) := true.B
    }
  }

  val responseHeld = RegInit(false.B)
  val heldResponseId = RegInit(0.U(idBits.W))
  val responseCandidates = VecInit((0 until entries).map { i =>
    val readDone = Mux(size(i) === 6.U, dataMask(i).andR, dataMask(i)(address(i)(5)))
    (state(i) === sRead && readDone) ||
      (state(i) === sWriteComp && completion(i) && dataSent(i))
  })
  val responseId = Mux(responseHeld, heldResponseId, PriorityEncoder(responseCandidates))
  val responseIsRead = state(responseId) === sRead
  io.d.valid := responseCandidates(responseId)
  when (!responseHeld && io.d.valid && !io.d.ready) {
    responseHeld := true.B
    heldResponseId := responseId
  }
  io.d.bits := 0.U.asTypeOf(io.d.bits)
  io.d.bits.opcode := Mux(responseIsRead, 1.U, 0.U)
  io.d.bits.size := size(responseId)
  io.d.bits.source := source(responseId)
  io.d.bits.data := Mux(address(responseId)(5), data1(responseId), data0(responseId))
  io.d.bits.denied := denied(responseId)
  io.d.bits.corrupt := responseIsRead && corrupt(responseId)
  when (io.d.fire) {
    responseHeld := false.B
    state(responseId) := sIdle
  }

  io.chi.rxSnp.ready := false.B
  io.bad := io.a.valid && io.a.bits.corrupt ||
    (io.chi.rxRsp.valid && !rxRspValid) || (io.chi.rxDat.valid && !rxDatValid)
  io.busy := state.map(_ =/= sIdle).reduce(_ || _)

  when (io.a.valid && io.a.bits.opcode > 2.U) {
    assert(false.B, "unsupported Uncache TileLink A opcode")
  }
}

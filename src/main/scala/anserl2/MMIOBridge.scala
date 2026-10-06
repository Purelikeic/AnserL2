package anserl2

import chisel3._
import chisel3.util._

/** One-outstanding Non-cacheable read/write bridge for the Compact CHI boundary. */
class MMIOBridge(c: CompactChiParams, d: ChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new CCHIREQ(c, p)))
    val upDatIn = Flipped(Decoupled(new CCHIRXDATFlit(c)))
    val upRsp = Decoupled(new CCHITXRSPFlit(c))
    val upDat = Decoupled(new CCHITXDATFlit(c))
    val downReq = Decoupled(new CHITXREQFlit(d))
    val downRsp = Flipped(Decoupled(new CHIDownstreamResp(d)))
    val downDat = Flipped(Decoupled(new CHIDownstreamData(d)))
    val downTxDat = Decoupled(new CHITXDATFlit(d))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
    val homeNodeId = Input(UInt(d.nodeIdBits.W))
  })

  val Seq(sIdle, sWriteDBID, sCollectWrite, sSendReq, sWaitRead,
    sWaitWriteDBID, sSendWriteData, sWaitWriteComp, sSendWriteComp) = Enum(9)
  val state = RegInit(sIdle)
  val reqReg = RegInit(0.U.asTypeOf(new CCHIREQ(c, p)))
  val readDatValid = RegInit(false.B)
  val readDatReg = RegInit(0.U.asTypeOf(new CHIDownstreamData(d)))
  val writeData = RegInit(VecInit(Seq.fill(p.beatCount)(0.U(c.dataBits.W))))
  val writeByteEn = RegInit(VecInit(Seq.fill(p.beatCount)(0.U(c.byteEnableBits.W))))
  val writeMask = RegInit(0.U(p.beatCount.W))
  val writeCombined = RegInit(false.B)
  val writeCompErr = RegInit(0.U(d.respErrBits.W))
  val sendBeat = RegInit(0.U(1.W))
  val writeTgt = RegInit(0.U(d.nodeIdBits.W))
  val writeTxn = RegInit(0.U(d.dbidBits.W))
  val mmioDownTxn = (BigInt(1) << (d.txnIdBits - 1)).U(d.txnIdBits.W)
  val mmioUpDBID = (BigInt(1) << (c.dbidBits - 1)).U(c.dbidBits.W)

  val isRead = io.req.bits.opcode === CompactChiOpcode.Req.ReadNoSnp
  val isWrite = io.req.bits.opcode === CompactChiOpcode.Req.WriteNoSnpPtl ||
    io.req.bits.opcode === CompactChiOpcode.Req.WriteNoSnpFull
  io.req.ready := state === sIdle && (isRead || isWrite)
  when (io.req.fire) {
    reqReg := io.req.bits
    writeMask := 0.U
    readDatValid := false.B
    state := Mux(isRead, sSendReq, sWriteDBID)
  }

  io.upRsp.valid := state === sWriteDBID || state === sSendWriteComp
  io.upRsp.bits := 0.U.asTypeOf(new CCHITXRSPFlit(c))
  io.upRsp.bits.txnID := reqReg.txnID
  io.upRsp.bits.srcID := reqReg.tgtID
  io.upRsp.bits.tgtID := reqReg.srcID
  io.upRsp.bits.opcode := Mux(state === sWriteDBID,
    CompactChiOpcode.Rsp.CompDBIDResp, CompactChiOpcode.Rsp.Comp)
  io.upRsp.bits.respErr := Mux(state === sSendWriteComp, writeCompErr, 0.U)
  io.upRsp.bits.dbID := Mux(state === sWriteDBID, mmioUpDBID, 0.U)
  when (state === sWriteDBID && io.upRsp.fire) {
    state := sCollectWrite
  }
  when (state === sSendWriteComp && io.upRsp.fire) {
    state := sIdle
  }

  val upDataIdValid = io.upDatIn.bits.dataID < p.beatCount.U
  io.upDatIn.ready := state === sCollectWrite && upDataIdValid
  when (io.upDatIn.fire) {
    writeData(io.upDatIn.bits.dataID(0)) := io.upDatIn.bits.data
    writeByteEn(io.upDatIn.bits.dataID(0)) := io.upDatIn.bits.byteEnable
    val nextMask = writeMask | UIntToOH(io.upDatIn.bits.dataID, p.beatCount)
    writeMask := nextMask
    when (nextMask === Mux(reqReg.size === 6.U,
      Fill(p.beatCount, 1.U(1.W)), 1.U)) {
      state := sSendReq
    }
  }

  val requestIsWrite = reqReg.opcode === CompactChiOpcode.Req.WriteNoSnpPtl ||
    reqReg.opcode === CompactChiOpcode.Req.WriteNoSnpFull
  io.downReq.valid := state === sSendReq
  io.downReq.bits := 0.U.asTypeOf(new CHITXREQFlit(d))
  io.downReq.bits.txnID := mmioDownTxn
  io.downReq.bits.srcID := io.l2NodeId
  io.downReq.bits.tgtID := io.homeNodeId
  io.downReq.bits.opcode := Mux(requestIsWrite,
    Mux(reqReg.opcode === CompactChiOpcode.Req.WriteNoSnpFull,
      DownstreamOpcode.WriteNoSnpFull, DownstreamOpcode.WriteNoSnpPtl),
    DownstreamOpcode.ReadNoSnp)
  io.downReq.bits.size := reqReg.size
  io.downReq.bits.addr := reqReg.addr
  // No-retry contract: the MMIO bridge owns a reserved downstream TxnID and
  // runs with AllowRetry=0; a RetryAck would be a protocol error (asserted).
  io.downReq.bits.allowRetry := false.B
  when (io.downReq.fire) {
    state := Mux(requestIsWrite, sWaitWriteDBID, sWaitRead)
  }

  io.downRsp.ready := state === sWaitWriteDBID || state === sWaitWriteComp
  when (io.downRsp.fire && state === sWaitWriteDBID &&
    (io.downRsp.bits.opcode === DownstreamResponseOpcode.DBIDResp ||
      io.downRsp.bits.opcode === DownstreamResponseOpcode.CompDBIDResp)) {
    // CompDBIDResp completes the write; DBIDResp still expects a Comp.
    writeCombined := io.downRsp.bits.opcode === DownstreamResponseOpcode.CompDBIDResp
    writeTgt := io.downRsp.bits.srcID
    writeTxn := io.downRsp.bits.dbID
    sendBeat := 0.U
    state := sSendWriteData
  }
  assert(!(io.downRsp.fire && io.downRsp.bits.opcode === DownstreamResponseOpcode.RetryAck),
    "MMIO downstream request was retried despite AllowRetry=0")
  when (io.downRsp.fire && state === sWaitWriteComp &&
    io.downRsp.bits.opcode === DownstreamResponseOpcode.Comp) {
    writeCompErr := io.downRsp.bits.respErr
    state := sSendWriteComp
  }

  io.downTxDat.valid := state === sSendWriteData
  io.downTxDat.bits := 0.U.asTypeOf(new CHITXDATFlit(d))
  io.downTxDat.bits.txnID := writeTxn
  io.downTxDat.bits.srcID := io.l2NodeId
  io.downTxDat.bits.tgtID := writeTgt
  io.downTxDat.bits.opcode := DownstreamDataOpcode.NonCopyBackWrData
  io.downTxDat.bits.dataID := Mux(sendBeat === 0.U, 0.U, 2.U)
  io.downTxDat.bits.data := writeData(sendBeat)
  io.downTxDat.bits.byteEnable := writeByteEn(sendBeat)
  when (io.downTxDat.fire) {
    when (reqReg.size =/= 6.U || sendBeat === 1.U) {
      // The combined CompDBIDResp variant completes without a downstream
      // Comp; the split DBIDResp+Comp variant waits for it.
      state := Mux(writeCombined, sSendWriteComp, sWaitWriteComp)
    }.otherwise {
      sendBeat := 1.U
    }
  }

  io.downDat.ready := state === sWaitRead && !readDatValid
  when (io.downDat.fire) {
    readDatValid := true.B
    readDatReg := io.downDat.bits
  }

  io.upDat.valid := readDatValid
  io.upDat.bits := 0.U.asTypeOf(new CCHITXDATFlit(c))
  io.upDat.bits.txnID := reqReg.txnID
  io.upDat.bits.srcID := reqReg.tgtID
  io.upDat.bits.tgtID := reqReg.srcID
  io.upDat.bits.opcode := CompactChiOpcode.Dat.CompData
  io.upDat.bits.respErr := readDatReg.respErr
  io.upDat.bits.resp := readDatReg.resp
  io.upDat.bits.dataID := Mux(readDatReg.dataID === 2.U, 1.U, 0.U)
  io.upDat.bits.data := readDatReg.data
  when (io.upDat.fire) {
    readDatValid := false.B
    when (reqReg.size =/= 6.U || readDatReg.dataID === 2.U) {
      state := sIdle
    }
  }

  assert(!io.req.valid || isRead || isWrite,
    "MMIOBridge accepts only ReadNoSnp and WriteNoSnp requests")
}

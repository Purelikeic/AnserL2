package anserl2

import chisel3._
import chisel3.util._

/** One-outstanding Non-cacheable read bridge for the Compact CHI boundary. */
class MMIOBridge(c: CompactChiParams, d: ChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new CCHIREQ(c, p)))
    val downReq = Decoupled(new CHITXREQFlit(d))
    val downRsp = Flipped(Decoupled(new CHIDownstreamResp(d)))
    val downDat = Flipped(Decoupled(new CHIDownstreamData(d)))
    val upDat = Decoupled(new CCHITXDATFlit(c))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
    val homeNodeId = Input(UInt(d.nodeIdBits.W))
  })

  val active = RegInit(false.B)
  val reqSent = RegInit(false.B)
  val reqReg = RegInit(0.U.asTypeOf(new CCHIREQ(c, p)))
  val datValid = RegInit(false.B)
  val datReg = RegInit(0.U.asTypeOf(new CHIDownstreamData(d)))
  val mmioTxnId = (BigInt(1) << (d.txnIdBits - 1)).U(d.txnIdBits.W)

  io.req.ready := !active
  when (io.req.fire) {
    active := true.B
    reqSent := false.B
    reqReg := io.req.bits
  }

  io.downReq.valid := active && !reqSent
  io.downReq.bits := 0.U.asTypeOf(new CHITXREQFlit(d))
  io.downReq.bits.txnID := mmioTxnId
  io.downReq.bits.srcID := io.l2NodeId
  io.downReq.bits.tgtID := io.homeNodeId
  io.downReq.bits.opcode := DownstreamOpcode.ReadNoSnp
  io.downReq.bits.size := reqReg.size
  io.downReq.bits.addr := reqReg.addr
  io.downReq.bits.allowRetry := true.B
  when (io.downReq.fire) {
    reqSent := true.B
  }

  io.downRsp.ready := true.B
  io.downDat.ready := active && reqSent && !datValid
  when (io.downDat.fire) {
    datValid := true.B
    datReg := io.downDat.bits
  }

  io.upDat.valid := datValid
  io.upDat.bits := 0.U.asTypeOf(new CCHITXDATFlit(c))
  io.upDat.bits.txnID := reqReg.txnID
  io.upDat.bits.srcID := reqReg.tgtID
  io.upDat.bits.tgtID := reqReg.srcID
  io.upDat.bits.opcode := CompactChiOpcode.Dat.CompData
  io.upDat.bits.dbID := 0.U
  io.upDat.bits.respErr := datReg.respErr
  io.upDat.bits.resp := datReg.resp
  io.upDat.bits.dataID := Mux(datReg.dataID === 2.U, 1.U, 0.U)
  io.upDat.bits.data := datReg.data
  io.upDat.bits.dataSource := 0.U
  io.upDat.bits.cBusy := 0.U
  io.upDat.bits.traceTag := false.B

  val twoBeats = reqReg.size === 6.U
  val lastBeat = !twoBeats || datReg.dataID === 2.U
  when (io.upDat.fire) {
    datValid := false.B
    when (lastBeat) {
      active := false.B
      reqSent := false.B
    }
  }

  assert(!io.req.valid || io.req.bits.opcode === CompactChiOpcode.Req.ReadNoSnp,
    "MMIOBridge only accepts ReadNoSnp")
}

package anserl2

import chisel3._
import chisel3.util._

/**
  * Slice ingress shell. It wires the implemented protocol ingress, request
  * buffering, entrance arbitration, directory lookup, and MSHR broadcasts.
  * MainPipe and transaction completion are intentionally separate stages.
  */
class L2Slice(c: CompactChiParams, d: ChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new CCHIREQ(c, p)))
    val vaddr = Input(UInt(ProtocolWidths.vaddr.W))
    val prefetchTask = Flipped(Decoupled(new PrefetchReq(p)))
    val evt = Flipped(Decoupled(new CCHIEVT(c, p)))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
    val upRsp = Decoupled(new CCHITXRSPFlit(c))
    val upDat = Decoupled(new CCHITXDATFlit(c))
    val upSnp = Decoupled(new CCHISNPFlit(c))
    val upRspIn = Flipped(Decoupled(new CCHIRXRSPFlit(c)))
    val upDatIn = Flipped(Decoupled(new CCHIRXDATFlit(c)))
    val downReq = Decoupled(new CHITXREQFlit(d))
    val downRsp = Flipped(Decoupled(new CHIDownstreamResp(d)))
    val downDat = Flipped(Decoupled(new CHIDownstreamData(d)))
    val downSnp = Flipped(Decoupled(new CHISNPFlit(d)))
    val downTxRsp = Decoupled(new CHIRSPFlit(d))
    val downTxDat = Decoupled(new CHITXDATFlit(d))
    val taskToPipe_s2 = Output(Valid(new TaskBundle(p)))
    val dirResp_s3 = Output(Valid(new DirResult(p)))
    val replResp_s3 = Output(Valid(new ReplacerResult(p)))
    val msInfo = Output(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
    val resetFinish = Output(Bool())
    val flush = Input(Bool())
    val flushDone = Output(Bool())
  })

  val rxreq = Module(new CCHIRXREQ(c, p))
  val rxevt = Module(new CCHIRXEVT(c, p))
  val reqBuffer = Module(new RequestBuffer(p))
  val requestArb = Module(new RequestArb(p))
  val directory = Module(new Directory(p))
  val mshrCtl = Module(new MSHRCtl(c, d, p))
  val mainPipe = Module(new MainPipe(p))
  val dataStorage = Module(new DataStorage(p))
  val txRsp = Module(new CCHITXRSP(c, p))
  val txDat = Module(new CCHITXDAT(c, p))
  val txReq = Module(new CHITXREQ(d, p))
  val rxRsp = Module(new CHIRXRSP(d))
  val rxDat = Module(new CHIRXDAT(d))
  val refillBuffer = Module(new RefillBuffer(p))
  val writeBackBuffer = Module(new WriteBackBuffer(p))
  val rxSnp = Module(new CHIRXSNP(d, p))
  val txSnp = Module(new CCHITXSNP(c))
  val upRxRsp = Module(new CCHIRXRSP(c))
  val upRxDat = Module(new CCHIRXDAT(c, p))
  val upstreamRespCtl = Module(new UpstreamRespCtl(c, p))
  val writeBackCtl = Module(new WriteBackCtl(c, p))
  val downTxRsp = Module(new CHITXRSP(d, p))
  val downTxDat = Module(new CHITXDAT(d, p))
  val dctTxDat = Module(new CHITXDAT(d, p))
  val downDatArb = Module(new Arbiter(new CHITXDATFlit(d), 2))
  val taskQueueDepth = math.max(4, p.mshrCount)
  val cchiRspQueue = Module(new Queue(new TaskBundle(p), taskQueueDepth))
  val cchiDatQueue = Module(new Queue(new TaskWithData(p), taskQueueDepth))
  val chiRspQueue = Module(new Queue(new TaskBundle(p), taskQueueDepth))
  val chiDatQueue = Module(new Queue(new TaskWithData(p), taskQueueDepth))
  val dctQueue = Module(new Queue(new TaskWithData(p), taskQueueDepth))
  val flushCtl = Module(new FlushCtl(p))
  val reqEntranceArb = Module(new Arbiter(new TaskBundle(p), 2))
  val mshrTaskArb = Module(new Arbiter(new TaskBundle(p), 2))
  val mshrFree_q = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  mshrFree_q := VecInit(Seq.fill(p.mshrCount)(false.B))
  when (mainPipe.io.mshrDone.valid) {
    mshrFree_q(mainPipe.io.mshrDone.bits) := true.B
  }

  rxreq.io.req <> io.req
  rxreq.io.vaddr := io.vaddr
  rxreq.io.prefetchTask <> io.prefetchTask
  reqBuffer.io.in <> rxreq.io.task

  rxevt.io.evt <> io.evt
  requestArb.io.evtTask <> rxevt.io.task
  reqEntranceArb.io.in(0) <> reqBuffer.io.out
  reqEntranceArb.io.in(1) <> flushCtl.io.task
  requestArb.io.reqTask <> reqEntranceArb.io.out
  flushCtl.io.flush := io.flush
  flushCtl.io.lineDone := mainPipe.io.cmoLineDone
  // Hold Flush tasks while any downstream Snoop task sits in s2-s5. Only
  // registered stage indicators feed this so the hold does not close a
  // combinational loop back through the entrance arbitration.
  flushCtl.io.snpBlock :=
    (requestArb.io.statusVecToTX(1).valid && requestArb.io.statusVecToTX(1).bits.channel === TaskChannel.Snp) ||
    mainPipe.io.statusVecToTX.map(s => s.valid && s.bits.channel === TaskChannel.Snp).reduce(_ || _)
  io.flushDone := flushCtl.io.done

  requestArb.io.snpTask <> rxSnp.io.task
  rxSnp.io.snp <> io.downSnp
  rxSnp.io.msInfo := mshrCtl.io.msInfo
  rxSnp.io.wbbInfo := writeBackCtl.io.info
  mshrTaskArb.io.in(0) <> mshrCtl.io.mshrTask
  mshrTaskArb.io.in(1) <> writeBackCtl.io.drainTask
  requestArb.io.mshrTask <> mshrTaskArb.io.out
  requestArb.io.fromMSHRCtl := mshrCtl.io.block
  // Transmit task admission accounting: every task already in the pipe
  // (s2/s3 by declared target, s4/s5 by pending target) plus the tasks
  // already queued reserve a slot in their target queue, so an in-flight
  // task can never reach a full queue. MSHR replays are admitted with two
  // slots of headroom (CoupledL2's blockMSHRReqEntrance rule).
  def txQueueCount(target: Int): UInt = target match {
    case TxTarget.CchiRsp => cchiRspQueue.io.count
    case TxTarget.CchiDat => cchiDatQueue.io.count
    case TxTarget.ChiRsp  => chiRspQueue.io.count
    case TxTarget.ChiDat  => chiDatQueue.io.count
    case TxTarget.Dct     => dctQueue.io.count
  }
  def txInflight(target: Int): UInt = {
    val s2Status = requestArb.io.statusVecToTX(1)
    val s3Task = requestArb.io.taskToPipe_s2
    val s4Status = mainPipe.io.statusVecToTX(1)
    val s5Status = mainPipe.io.statusVecToTX(2)
    val pipeTasks = Seq(s2Status.valid && s2Status.bits.txTarget(target),
      s3Task.valid && s3Task.bits.txTarget(target),
      s4Status.valid && s4Status.bits.txTarget(target),
      s5Status.valid && s5Status.bits.txTarget(target))
    txQueueCount(target) +& PopCount(pipeTasks)
  }
  def txNearFull(target: Int): Bool = txInflight(target) >= taskQueueDepth.U
  def txNearFullMshr(target: Int): Bool = txInflight(target) >= (taskQueueDepth - 2).U
  requestArb.io.fromMainPipe := 0.U.asTypeOf(new BlockInfo)
  requestArb.io.fromMainPipe.blockREQ := txNearFull(TxTarget.CchiRsp) ||
    txNearFull(TxTarget.CchiDat)
  requestArb.io.fromMainPipe.blockSNP := txNearFull(TxTarget.ChiRsp) ||
    txNearFull(TxTarget.ChiDat) || txNearFull(TxTarget.Dct)
  requestArb.io.fromMainPipe.blockEVT := txNearFull(TxTarget.CchiRsp)
  requestArb.io.fromMainPipe.blockMSHR := txNearFullMshr(TxTarget.CchiRsp) ||
    txNearFullMshr(TxTarget.CchiDat) || txNearFullMshr(TxTarget.ChiRsp) ||
    txNearFullMshr(TxTarget.ChiDat) || txNearFullMshr(TxTarget.Dct)
  when (mainPipe.io.statusVecToTX(2).valid) {
    val s5Target = mainPipe.io.statusVecToTX(2).bits.txTarget
    assert(!s5Target(TxTarget.CchiRsp) || cchiRspQueue.io.enq.ready,
      "s5 task lost its upstream response queue slot")
    assert(!s5Target(TxTarget.CchiDat) || cchiDatQueue.io.enq.ready,
      "s5 task lost its upstream data queue slot")
    assert(!s5Target(TxTarget.ChiRsp) || chiRspQueue.io.enq.ready,
      "s5 task lost its downstream response queue slot")
    assert(!(s5Target(TxTarget.ChiDat) && !(chiDatQueue.io.enq.ready &&
      (!s5Target(TxTarget.Dct) || dctQueue.io.enq.ready))),
      "s5 task lost its downstream data/DCT queue slot")
  }
  requestArb.io.fromUpTXRSP := txNearFull(TxTarget.CchiRsp)
  requestArb.io.fromUpTXDAT := txNearFull(TxTarget.CchiDat)
  requestArb.io.fromDownTXREQ := !txReq.io.task.ready
  requestArb.io.fromDownTXRSP := txNearFull(TxTarget.ChiRsp)
  requestArb.io.fromDownTXDAT := txNearFull(TxTarget.ChiDat) ||
    txNearFull(TxTarget.Dct)
  requestArb.io.msInfo := mshrCtl.io.msInfo

  reqBuffer.io.mshrInfo := mshrCtl.io.msInfo
  reqBuffer.io.mainPipeBlock := VecInit(Seq.fill(2)(false.B))
  reqBuffer.io.taskFromArb_s2 := requestArb.io.taskToPipe_s2
  reqBuffer.io.s1Entrance := requestArb.io.s1Entrance
  mshrCtl.io.aMergeTask := reqBuffer.io.aMergeTask

  directory.io.read <> requestArb.io.dirRead_s1
  directory.io.metaWReq <> mainPipe.io.metaWReq
  directory.io.tagWReq <> mainPipe.io.tagWReq
  directory.io.msInfo := mshrCtl.io.msInfo

  mshrCtl.io.free := mshrFree_q
  mshrCtl.io.upRespInfo := upstreamRespCtl.io.info
  mshrCtl.io.replResp := directory.io.replResp
  mshrCtl.io.victimDataReady := mainPipe.io.victimDataReady
  mshrCtl.io.victimReleaseDone := mainPipe.io.victimReleaseDone

  mainPipe.io.taskFromArb_s2 := requestArb.io.taskToPipe_s2
  mainPipe.io.dirResp_s3 := directory.io.resp
  mainPipe.io.replResp_s3 := directory.io.replResp
  mainPipe.io.refillBufResp_s3 := refillBuffer.io.resp
  mainPipe.io.writeBackBufResp_s3 := writeBackBuffer.io.resp
  mshrCtl.io.mshrAlloc_s3 <> mainPipe.io.mshrAlloc_s3
  mainPipe.io.mshrAllocPtr := mshrCtl.io.mshrAllocPtr
  mainPipe.io.dsRdata_s5 := dataStorage.io.rdata
  mainPipe.io.dsError_s5 := dataStorage.io.error
  dataStorage.io.en := mainPipe.io.dsReq_s3.valid
  dataStorage.io.req := mainPipe.io.dsReq_s3
  dataStorage.io.wdata := mainPipe.io.dsWdata_s3

  cchiRspQueue.io.enq <> mainPipe.io.cchiTXRSPTask
  cchiDatQueue.io.enq <> mainPipe.io.cchiTXDATTask
  chiRspQueue.io.enq <> mainPipe.io.chiTXRSPTask
  chiDatQueue.io.enq <> mainPipe.io.chiTXDATTask
  dctQueue.io.enq <> mainPipe.io.chiDCTTask

  txRsp.io.task <> upstreamRespCtl.io.rspOut
  txRsp.io.l2NodeId := io.l2NodeId
  upstreamRespCtl.io.rspIn <> writeBackCtl.io.taskOut
  writeBackCtl.io.taskIn <> cchiRspQueue.io.deq
  writeBackCtl.io.dataResp := upRxDat.io.dataResp
  writeBackCtl.io.drainDone := mainPipe.io.writeBackDrainDone
  txDat.io.task <> upstreamRespCtl.io.datOut
  txDat.io.l2NodeId := io.l2NodeId
  upstreamRespCtl.io.datIn <> cchiDatQueue.io.deq
  io.upRsp <> txRsp.io.rsp
  io.upDat <> txDat.io.dat

  rxRsp.io.rsp <> io.downRsp
  rxDat.io.dat <> io.downDat
  mshrCtl.io.chiRXRSP := rxRsp.io.resp
  mshrCtl.io.chiRXDAT := rxDat.io.data
  txReq.io.task <> mshrCtl.io.chiTXREQTask
  txReq.io.l2NodeId := io.l2NodeId
  io.downReq <> txReq.io.req
  refillBuffer.io.w := mshrCtl.io.refillWrite
  refillBuffer.io.read := requestArb.io.refillBufRead_s2
  writeBackBuffer.io.read := requestArb.io.writeBackBufRead_s2
  writeBackBuffer.io.wRxDat := {
    val rxDat = Wire(Valid(new WBBWrite(p)))
    val isSnpRespData = upRxDat.io.dataResp.valid &&
      upRxDat.io.dataResp.bits.opcode === CompactChiOpcode.Dat.SnpRespData
    rxDat.valid := Mux(isSnpRespData, upRxDat.io.writeBack.valid,
      writeBackCtl.io.writeBack.valid)
    rxDat.bits := Mux(isSnpRespData, upRxDat.io.writeBack.bits,
      writeBackCtl.io.writeBack.bits)
    rxDat
  }
  writeBackBuffer.io.wVictim := mainPipe.io.victimWrite
  writeBackBuffer.io.wNested.valid := false.B
  writeBackBuffer.io.wNested.bits := 0.U.asTypeOf(new WBBWrite(p))

  txSnp.io.task <> mshrCtl.io.cchiSnoopTask
  txSnp.io.l2NodeId := io.l2NodeId(c.downstreamNodeIdBits - 1, 0)
  io.upSnp <> txSnp.io.snp
  upRxRsp.io.rsp <> io.upRspIn
  upRxDat.io.dat <> io.upDatIn
  mshrCtl.io.snpResp.valid := upRxRsp.io.snpResp.valid
  mshrCtl.io.snpResp.bits := upRxRsp.io.snpResp.bits
  upRxRsp.io.snpResp.ready := true.B
  mshrCtl.io.snpDataResp := upRxDat.io.dataResp
  upstreamRespCtl.io.compAck.valid := upRxRsp.io.compAck.valid
  upstreamRespCtl.io.compAck.bits := upRxRsp.io.compAck.bits
  upRxRsp.io.compAck.ready := true.B

  downTxRsp.io.task <> chiRspQueue.io.deq
  downTxRsp.io.mshrRsp <> mshrCtl.io.chiTXRSP
  downTxRsp.io.l2NodeId := io.l2NodeId
  io.downTxRsp <> downTxRsp.io.rsp
  downTxDat.io.task <> chiDatQueue.io.deq
  downTxDat.io.l2NodeId := io.l2NodeId
  dctTxDat.io.task <> dctQueue.io.deq
  dctTxDat.io.l2NodeId := io.l2NodeId
  downDatArb.io.in(0) <> downTxDat.io.dat
  downDatArb.io.in(1) <> dctTxDat.io.dat
  io.downTxDat <> downDatArb.io.out

  io.taskToPipe_s2 := requestArb.io.taskToPipe_s2
  io.dirResp_s3 := directory.io.resp
  io.replResp_s3 := directory.io.replResp
  io.msInfo := mshrCtl.io.msInfo
  io.resetFinish := requestArb.io.resetFinish
}

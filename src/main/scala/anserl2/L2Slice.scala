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
    val downReq = Decoupled(new CHITXREQFlit(d))
    val downRsp = Flipped(Decoupled(new CHIDownstreamResp(d)))
    val downDat = Flipped(Decoupled(new CHIDownstreamData(d)))
    val taskToPipe_s2 = Output(Valid(new TaskBundle(p)))
    val dirResp_s3 = Output(Valid(new DirResult(p)))
    val replResp_s3 = Output(Valid(new ReplacerResult(p)))
    val msInfo = Output(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
    val resetFinish = Output(Bool())
  })

  val rxreq = Module(new CCHIRXREQ(c, p))
  val rxevt = Module(new CCHIRXEVT(c, p))
  val reqBuffer = Module(new RequestBuffer(p))
  val requestArb = Module(new RequestArb(p))
  val directory = Module(new Directory(p))
  val mshrCtl = Module(new MSHRCtl(d, p))
  val mainPipe = Module(new MainPipe(p))
  val dataStorage = Module(new DataStorage(p))
  val txRsp = Module(new CCHITXRSP(c, p))
  val txDat = Module(new CCHITXDAT(c, p))
  val txReq = Module(new CHITXREQ(d, p))
  val rxRsp = Module(new CHIRXRSP(d))
  val rxDat = Module(new CHIRXDAT(d))
  val refillBuffer = Module(new RefillBuffer(p))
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
  requestArb.io.reqTask <> reqBuffer.io.out

  requestArb.io.snpTask.valid := false.B
  requestArb.io.snpTask.bits := 0.U.asTypeOf(new TaskBundle(p))
  requestArb.io.mshrTask <> mshrCtl.io.mshrTask
  requestArb.io.fromMSHRCtl := 0.U.asTypeOf(new BlockInfo)
  requestArb.io.fromMainPipe := 0.U.asTypeOf(new BlockInfo)
  requestArb.io.fromUpTXRSP := false.B
  requestArb.io.fromUpTXDAT := false.B
  requestArb.io.fromDownTXREQ := false.B
  requestArb.io.fromDownTXRSP := false.B
  requestArb.io.fromDownTXDAT := false.B
  requestArb.io.msInfo := mshrCtl.io.msInfo

  reqBuffer.io.mshrInfo := mshrCtl.io.msInfo
  reqBuffer.io.mainPipeBlock := VecInit(Seq.fill(2)(false.B))
  reqBuffer.io.taskFromArb_s2 := requestArb.io.taskToPipe_s2
  reqBuffer.io.s1Entrance := requestArb.io.s1Entrance

  directory.io.read <> requestArb.io.dirRead_s1
  directory.io.metaWReq <> mainPipe.io.metaWReq
  directory.io.tagWReq <> mainPipe.io.tagWReq
  directory.io.msInfo := mshrCtl.io.msInfo

  mshrCtl.io.free := mshrFree_q

  mainPipe.io.taskFromArb_s2 := requestArb.io.taskToPipe_s2
  mainPipe.io.dirResp_s3 := directory.io.resp
  mainPipe.io.replResp_s3 := directory.io.replResp
  mainPipe.io.refillBufResp_s3 := refillBuffer.io.resp
  mshrCtl.io.mshrAlloc_s3 <> mainPipe.io.mshrAlloc_s3
  mainPipe.io.dsRdata_s5 := dataStorage.io.rdata
  mainPipe.io.dsError_s5 := dataStorage.io.error
  dataStorage.io.en := mainPipe.io.dsReq_s3.valid
  dataStorage.io.req := mainPipe.io.dsReq_s3
  dataStorage.io.wdata := mainPipe.io.dsWdata_s3

  txRsp.io.task <> mainPipe.io.cchiTXRSPTask
  txRsp.io.l2NodeId := io.l2NodeId
  io.upRsp <> txRsp.io.rsp
  txDat.io.task <> mainPipe.io.cchiTXDATTask
  txDat.io.l2NodeId := io.l2NodeId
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

  io.taskToPipe_s2 := requestArb.io.taskToPipe_s2
  io.dirResp_s3 := directory.io.resp
  io.replResp_s3 := directory.io.replResp
  io.msInfo := mshrCtl.io.msInfo
  io.resetFinish := requestArb.io.resetFinish
}

package anserl2

import chisel3._
import chisel3.util._

/**
  * Slice ingress shell. It wires the implemented protocol ingress, request
  * buffering, entrance arbitration, directory lookup, and MSHR broadcasts.
  * MainPipe and transaction completion are intentionally separate stages.
  */
class L2Slice(c: CompactChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new CCHIREQ(c, p)))
    val vaddr = Input(UInt(ProtocolWidths.vaddr.W))
    val prefetchTask = Flipped(Decoupled(new PrefetchReq(p)))
    val evt = Flipped(Decoupled(new CCHIEVT(c, p)))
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
  val mshrCtl = Module(new MSHRCtl(p))

  rxreq.io.req <> io.req
  rxreq.io.vaddr := io.vaddr
  rxreq.io.prefetchTask <> io.prefetchTask
  reqBuffer.io.in <> rxreq.io.task

  rxevt.io.evt <> io.evt
  requestArb.io.evtTask <> rxevt.io.task
  requestArb.io.reqTask <> reqBuffer.io.out

  requestArb.io.snpTask.valid := false.B
  requestArb.io.snpTask.bits := 0.U.asTypeOf(new TaskBundle(p))
  requestArb.io.mshrTask.valid := false.B
  requestArb.io.mshrTask.bits := 0.U.asTypeOf(new TaskBundle(p))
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
  directory.io.metaWReq.valid := false.B
  directory.io.metaWReq.bits := 0.U.asTypeOf(new MetaWrite(p))
  directory.io.tagWReq.valid := false.B
  directory.io.tagWReq.bits := 0.U.asTypeOf(new TagWrite(p))
  directory.io.msInfo := mshrCtl.io.msInfo

  mshrCtl.io.mshrAlloc_s3.valid := false.B
  mshrCtl.io.mshrAlloc_s3.bits := 0.U.asTypeOf(new MSHRRequest(p))
  mshrCtl.io.free := VecInit(Seq.fill(p.mshrCount)(false.B))

  io.taskToPipe_s2 := requestArb.io.taskToPipe_s2
  io.dirResp_s3 := directory.io.resp
  io.replResp_s3 := directory.io.replResp
  io.msInfo := mshrCtl.io.msInfo
  io.resetFinish := requestArb.io.resetFinish
}

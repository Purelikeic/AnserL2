package anserl2

import chisel3._
import chisel3.util._

/**
  * Initial MainPipe decision stage.
  *
  * This stage owns the s3 decision boundary: it either allocates an MSHR for
  * a directory miss/maintenance request, starts a DataStorage read for a
  * local hit, or emits a local no-data completion. Data-bearing completion,
  * directory writes, and MSHR replay tasks are subsequent stages.
  */
class MainPipe(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val taskFromArb_s2 = Input(Valid(new TaskBundle(p)))
    val dirResp_s3 = Input(Valid(new DirResult(p)))
    val replResp_s3 = Input(Valid(new ReplacerResult(p)))
    val refillBufResp_s3 = Input(Valid(new DSBlock(p)))
    val dsRdata_s5 = Input(new DSBlock(p))
    val dsError_s5 = Input(Bool())
    val mshrAlloc_s3 = Output(Valid(new MSHRRequest(p)))
    val cchiTXRSPTask = Decoupled(new TaskBundle(p))
    val cchiTXDATTask = Decoupled(new TaskWithData(p))
    val metaWReq = Output(Valid(new MetaWrite(p)))
    val tagWReq = Output(Valid(new TagWrite(p)))
    val mshrDone = Output(Valid(UInt(p.mshrBits.W)))
    val dsReq_s3 = Output(Valid(new DSRequest(p)))
    val dsWdata_s3 = Output(new DSBlock(p))
  })

  val task = io.taskFromArb_s2.bits
  val dir = io.dirResp_s3.bits
  val isReplay = task.mshrTask && task.refill && io.replResp_s3.valid
  val active = io.taskFromArb_s2.valid && (io.dirResp_s3.valid || isReplay)
  val isMaintenance = InternalOpcode.isCmo(task.opcode)
  val isMiss = !Mux(isReplay, true.B, dir.hit)
  val isEvent = task.opcode === InternalOpcode.Evict ||
    task.opcode === InternalOpcode.WriteBackFull
  val needsMshr = active && !task.mshrTask && !isEvent &&
    (isMiss || isMaintenance || task.opcode === InternalOpcode.ReadUnique ||
      task.opcode === InternalOpcode.MakeUnique)

  val readTask_q = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  val dsReq_q = RegInit(0.U.asTypeOf(new DSRequest(p)))
  val readPending1 = RegInit(false.B)
  val readPending2 = RegInit(false.B)
  io.mshrAlloc_s3.valid := needsMshr
  io.mshrAlloc_s3.bits.task := task
  io.mshrAlloc_s3.bits.dirResult := dir

  val localNoData = active && !needsMshr &&
    (task.opcode === InternalOpcode.Evict ||
      task.opcode === InternalOpcode.WriteBackFull ||
      task.opcode === InternalOpcode.MakeUnique)
  io.cchiTXRSPTask.valid := localNoData
  io.cchiTXRSPTask.bits := task
  io.cchiTXRSPTask.bits.resp := 0.U
  io.cchiTXRSPTask.bits.denied := false.B
  io.cchiTXRSPTask.bits.corrupt := dir.error

  io.dsReq_s3.valid := (active && !needsMshr && InternalOpcode.isRead(task.opcode)) ||
    (isReplay && io.refillBufResp_s3.valid)
  val dsReqComputed = Wire(new DSRequest(p))
  dsReqComputed.set := task.set
  dsReqComputed.way := Mux(isReplay, io.replResp_s3.bits.way, dir.way)
  dsReqComputed.wen := isReplay && io.refillBufResp_s3.valid
  when (io.dsReq_s3.valid) {
    dsReq_q := dsReqComputed
  }
  io.dsReq_s3.bits := Mux(io.dsReq_s3.valid, dsReqComputed, dsReq_q)
  io.dsWdata_s3 := Mux(isReplay, io.refillBufResp_s3.bits, 0.U.asTypeOf(new DSBlock(p)))

  when (io.dsReq_s3.valid) {
    readTask_q := task
  }
  readPending1 := io.dsReq_s3.valid
  readPending2 := readPending1

  val localDataValid = readPending2
  val replayDataValid = isReplay && io.refillBufResp_s3.valid
  io.cchiTXDATTask.valid := localDataValid || replayDataValid
  io.cchiTXDATTask.bits.task := Mux(replayDataValid, task, readTask_q)
  io.cchiTXDATTask.bits.task.corrupt := Mux(replayDataValid, task.corrupt,
    readTask_q.corrupt) || io.dsError_s5
  io.cchiTXDATTask.bits.data := Mux(replayDataValid, io.refillBufResp_s3.bits, io.dsRdata_s5)

  io.metaWReq.valid := replayDataValid
  io.metaWReq.bits.set := task.set
  io.metaWReq.bits.way := io.replResp_s3.bits.way
  io.metaWReq.bits.meta := io.replResp_s3.bits.meta
  io.metaWReq.bits.meta.state := Mux(task.opcode === InternalOpcode.ReadUnique,
    CacheState.UC, CacheState.SC)
  io.metaWReq.bits.meta.client := true.B
  io.tagWReq.valid := replayDataValid
  io.tagWReq.bits.set := task.set
  io.tagWReq.bits.way := io.replResp_s3.bits.way
  io.tagWReq.bits.tag := task.tag
  io.mshrDone.valid := replayDataValid && io.cchiTXDATTask.ready
  io.mshrDone.bits := task.mshrId

  assert(!(io.replResp_s3.valid && !task.mshrTask),
    "replacement results are only valid for MSHR replay tasks")
}

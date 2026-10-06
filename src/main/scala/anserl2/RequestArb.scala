package anserl2

import chisel3._
import chisel3.util._

/**
  * s0/s1/s2 entrance arbitration. The detailed resource blocking is supplied
  * by MSHRCtl and MainPipe; this module only applies the documented priority
  * and keeps one MSHR replay task across a blocked directory cycle.
  */
class RequestArb(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val reqTask = Flipped(Decoupled(new TaskBundle(p)))
    val evtTask = Flipped(Decoupled(new TaskBundle(p)))
    val snpTask = Flipped(Decoupled(new TaskBundle(p)))
    val mshrTask = Flipped(Decoupled(new TaskBundle(p)))

    val dirRead_s1 = Decoupled(new DirRead(p))
    val taskInfo_s1 = Valid(new TaskBundle(p))
    val taskToPipe_s2 = Valid(new TaskBundle(p))
    val refillBufRead_s2 = Valid(new MSHRBufRead(p))
    val writeBackBufRead_s2 = Valid(new WBBRead(p))
    val s1Entrance = Valid(new PipeEntranceStatus(p))

    val fromMSHRCtl = Input(new BlockInfo)
    val fromMainPipe = Input(new BlockInfo)
    val fromUpTXRSP = Input(Bool())
    val fromUpTXDAT = Input(Bool())
    val fromDownTXREQ = Input(Bool())
    val fromDownTXRSP = Input(Bool())
    val fromDownTXDAT = Input(Bool())
    val msInfo = Input(Vec(p.mshrCount, Valid(new MSHRInfo(p))))

    val status_s1 = Output(new PipeEntranceStatus(p))
    val statusVec = Output(Vec(2, Valid(new PipeStatus(p))))
    val statusVecToTX = Output(Vec(2, Valid(new PipeStatusWithCCHI(p))))
    val wbfPending = Output(Bool())
    val resetFinish = Output(Bool())
  })

  val resetFinish = RegInit(false.B)
  val resetIdx = RegInit((p.sets - 1).U(p.setBits.W))
  when (!resetFinish) {
    when (resetIdx === 0.U) {
      resetFinish := true.B
    }.otherwise {
      resetIdx := resetIdx - 1.U
    }
  }
  io.resetFinish := resetFinish

  val replayValid = RegInit(false.B)
  val replayTask = RegInit(0.U.asTypeOf(new TaskBundle(p)))

  val baseReady = resetFinish && io.dirRead_s1.ready
  val mshrFire = io.mshrTask.valid && io.mshrTask.ready
  val replaySelected = replayValid
  val evtSelected = !replaySelected && io.evtTask.valid &&
    !io.fromMSHRCtl.blockEVT && !io.fromMainPipe.blockEVT
  val snpSelected = !replaySelected && !evtSelected && io.snpTask.valid &&
    !io.fromMSHRCtl.blockSNP && !io.fromMainPipe.blockSNP
  val reqSelected = !replaySelected && !evtSelected && !snpSelected &&
    io.reqTask.valid && !io.fromMSHRCtl.blockREQ && !io.fromMainPipe.blockREQ
  val selectedValid = replaySelected || evtSelected || snpSelected || reqSelected
  val selectedTask = Wire(new TaskBundle(p))
  selectedTask := Mux(replaySelected, replayTask,
    Mux(evtSelected, io.evtTask.bits,
      Mux(snpSelected, io.snpTask.bits, io.reqTask.bits)))
  val txBlockedForSelected =
    (selectedTask.txTarget(TxTarget.CchiRsp) && io.fromUpTXRSP) ||
      (selectedTask.txTarget(TxTarget.CchiDat) && io.fromUpTXDAT) ||
      (selectedTask.txTarget(TxTarget.ChiReq) && io.fromDownTXREQ) ||
      (selectedTask.txTarget(TxTarget.ChiRsp) && io.fromDownTXRSP) ||
      (selectedTask.txTarget(TxTarget.ChiDat) && io.fromDownTXDAT)
  val entranceReady = baseReady && !txBlockedForSelected
  val selectedFire = entranceReady && selectedValid && !mshrFire

  io.mshrTask.ready := resetFinish && !replayValid &&
    !io.fromMSHRCtl.blockMSHR && !io.fromMainPipe.blockMSHR
  io.evtTask.ready := selectedFire && !mshrFire && evtSelected
  io.snpTask.ready := selectedFire && !mshrFire && snpSelected
  io.reqTask.ready := selectedFire && !mshrFire && reqSelected

  io.dirRead_s1.valid := selectedFire
  io.dirRead_s1.bits.tag := selectedTask.tag
  io.dirRead_s1.bits.set := selectedTask.set
  io.dirRead_s1.bits.wayMask := Mux(selectedTask.wayMask.orR,
    selectedTask.wayMask, Fill(p.ways, 1.U(1.W)))
  io.dirRead_s1.bits.refill := selectedTask.refill
  io.dirRead_s1.bits.mshrId := selectedTask.mshrId
  io.dirRead_s1.bits.cmoAll := selectedTask.cmoAll
  io.dirRead_s1.bits.cmoWay := selectedTask.cmoWay
  io.dirRead_s1.bits.refillPrefetch := selectedTask.refillPrefetch

  when (mshrFire) {
    replayValid := true.B
    replayTask := io.mshrTask.bits
  }.elsewhen (selectedFire && replaySelected) {
    replayValid := false.B
  }

  val task_s2 = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  val task_s2_valid = RegInit(false.B)
  val taskPipe_q = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  val taskPipe_valid = RegInit(false.B)
  task_s2_valid := selectedFire
  taskPipe_valid := task_s2_valid
  when (task_s2_valid) {
    taskPipe_q := task_s2
  }
  when (selectedFire) {
    task_s2 := selectedTask
  }

  io.taskInfo_s1.valid := selectedFire
  io.taskInfo_s1.bits := selectedTask
  io.taskToPipe_s2.valid := taskPipe_valid
  io.taskToPipe_s2.bits := taskPipe_q

  io.refillBufRead_s2.valid := task_s2_valid && task_s2.mshrTask && task_s2.refill &&
    !task_s2.drainWriteBack
  io.refillBufRead_s2.bits.id := task_s2.mshrId
  io.writeBackBufRead_s2.valid := task_s2_valid && task_s2.mshrTask &&
    (task_s2.drainWriteBack || task_s2.replaceData)
  io.writeBackBufRead_s2.bits.id := Mux(task_s2.drainWriteBack,
    task_s2.writeBackId, task_s2.mshrId)

  io.s1Entrance.valid := selectedFire &&
    (selectedTask.channel =/= TaskChannel.Req || selectedTask.mshrTask && selectedTask.refill)
  io.s1Entrance.bits.valid := io.s1Entrance.valid
  io.s1Entrance.bits.channel := selectedTask.channel
  io.s1Entrance.bits.tag := selectedTask.tag
  io.s1Entrance.bits.set := selectedTask.set

  io.status_s1.valid := selectedFire
  io.status_s1.channel := selectedTask.channel
  io.status_s1.tag := selectedTask.tag
  io.status_s1.set := selectedTask.set

  io.statusVec(0).valid := selectedFire
  io.statusVec(0).bits.valid := selectedFire
  io.statusVec(0).bits.channel := selectedTask.channel
  io.statusVec(0).bits.mshrTask := selectedTask.mshrTask
  io.statusVec(0).bits.writeBackFull := selectedTask.writeBackFull
  io.statusVec(0).bits.pftResp := selectedTask.pftResp
  io.statusVec(1).valid := task_s2_valid
  io.statusVec(1).bits.valid := task_s2_valid
  io.statusVec(1).bits.channel := task_s2.channel
  io.statusVec(1).bits.mshrTask := task_s2.mshrTask
  io.statusVec(1).bits.writeBackFull := task_s2.writeBackFull
  io.statusVec(1).bits.pftResp := task_s2.pftResp

  for (i <- 0 until 2) {
    io.statusVecToTX(i).valid := io.statusVec(i).valid
    io.statusVecToTX(i).bits.valid := io.statusVec(i).valid
    io.statusVecToTX(i).bits.channel := io.statusVec(i).bits.channel
    io.statusVecToTX(i).bits.mshrTask := io.statusVec(i).bits.mshrTask
    io.statusVecToTX(i).bits.txTarget := (if (i == 0) selectedTask.txTarget else task_s2.txTarget)
    io.statusVecToTX(i).bits.writeBackFull := io.statusVec(i).bits.writeBackFull
    io.statusVecToTX(i).bits.pftResp := io.statusVec(i).bits.pftResp
  }
  io.wbfPending := io.evtTask.valid && io.evtTask.bits.opcode === InternalOpcode.WriteBackFull
}

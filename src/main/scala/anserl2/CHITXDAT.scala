package anserl2

import chisel3._
import chisel3.util._

/** Serializes a task with data onto the downstream CHI DAT channel. */
class CHITXDAT(d: ChiParams, p: CacheParams) extends Module {
  require(d.dataBits == p.dataBits)
  require(p.beatCount == 2)

  val io = IO(new Bundle {
    val task = Flipped(Decoupled(new TaskWithData(p)))
    val dat = Decoupled(new CHITXDATFlit(d))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
  })

  val active = RegInit(false.B)
  val taskReg = RegInit(0.U.asTypeOf(new TaskWithData(p)))
  val pendingMask = RegInit(0.U(p.beatCount.W))
  val fullMask = Fill(p.beatCount, 1.U(1.W))

  io.task.ready := !active
  when (io.task.fire) {
    active := true.B
    taskReg := io.task.bits
    pendingMask := Mux(io.task.bits.task.beatMask.orR, io.task.bits.task.beatMask, fullMask)
  }

  val firstBeat = Mux(taskReg.task.off(5), 1.U, 0.U)
  val secondBeat = Mux(taskReg.task.off(5), 0.U, 1.U)
  val firstLane = Mux(taskReg.task.off(5), 1.U, 0.U)
  val secondLane = Mux(taskReg.task.off(5), 0.U, 1.U)
  val currentBeat = Mux(pendingMask(firstBeat), firstBeat, secondBeat)
  val currentLane = Mux(currentBeat === firstBeat, firstLane, secondLane)
  val dataId = Mux(currentBeat === 1.U, 2.U, 0.U)
  when (io.dat.fire) {
    val nextMask = pendingMask & ~UIntToOH(currentBeat, p.beatCount)
    pendingMask := nextMask
    active := nextMask.orR
  }

  io.dat.valid := active
  io.dat.bits := 0.U.asTypeOf(new CHITXDATFlit(d))
  io.dat.bits.txnID := taskReg.task.txnID
  io.dat.bits.srcID := io.l2NodeId
  io.dat.bits.tgtID := taskReg.task.tgtID
  io.dat.bits.opcode := taskReg.task.chiOpcode(d.datOpcodeBits - 1, 0)
  io.dat.bits.dbID := taskReg.task.dbID
  io.dat.bits.homeNID := taskReg.task.homeNID
  // TXDAT carries OK/DERR. A producer marks unusable data corrupt;
  // non-data errors are returned through the response path.
  io.dat.bits.respErr := Mux(taskReg.task.corrupt, ChiRespErr.DERR, ChiRespErr.NoError)
  io.dat.bits.resp := taskReg.task.resp
  io.dat.bits.fwdState := taskReg.task.fwdState
  io.dat.bits.ccID := taskReg.task.off(5, 4)
  io.dat.bits.traceTag := taskReg.task.traceTag
  io.dat.bits.dataCheck := ChiDataIntegrity.oddParity(taskReg.data.data(currentLane), d.dataCheckBits)
  io.dat.bits.poison := Fill(d.poisonBits, taskReg.task.corrupt)
  io.dat.bits.dataID := dataId
  io.dat.bits.data := taskReg.data.data(currentLane)
  io.dat.bits.byteEnable := Mux(
    (taskReg.task.chiOpcode === DownstreamDataOpcode.CopyBackWrData && taskReg.task.resp === 0.U) ||
      taskReg.task.chiOpcode === DownstreamDataOpcode.WriteDataCancel,
    0.U, Fill(d.byteEnableBits, 1.U))
}

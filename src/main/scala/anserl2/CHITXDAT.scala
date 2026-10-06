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
  val beat = RegInit(false.B)
  io.task.ready := !active
  when (io.task.fire) {
    active := true.B
    taskReg := io.task.bits
    beat := false.B
  }
  when (io.dat.fire) {
    when (beat) { active := false.B }.otherwise { beat := true.B }
  }

  val firstId = Mux(taskReg.task.off(5), 2.U, 0.U)
  val secondId = Mux(taskReg.task.off(5), 0.U, 2.U)
  val firstLane = Mux(taskReg.task.off(5), 1.U, 0.U)
  val secondLane = Mux(taskReg.task.off(5), 0.U, 1.U)
  val dataId = Mux(beat, secondId, firstId)
  val lane = Mux(beat, secondLane, firstLane)

  io.dat.valid := active
  io.dat.bits.txnID := taskReg.task.txnID
  io.dat.bits.srcID := io.l2NodeId
  io.dat.bits.tgtID := taskReg.task.tgtID
  io.dat.bits.opcode := taskReg.task.chiOpcode(0)
  io.dat.bits.dbID := taskReg.task.dbID
  io.dat.bits.homeNID := taskReg.task.homeNID
  io.dat.bits.respErr := Mux(taskReg.task.denied, CompactChiRespErr.NDERR,
    Mux(taskReg.task.corrupt, CompactChiRespErr.DERR, CompactChiRespErr.NoError))
  io.dat.bits.resp := taskReg.task.resp
  io.dat.bits.dataID := dataId
  io.dat.bits.data := taskReg.data.data(lane)
  io.dat.bits.byteEnable := Fill(d.byteEnableBits, 1.U)
}

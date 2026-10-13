package anserl2

import chisel3._
import chisel3.util._

/** Serializes one internal cache-line response into two Compact CHI DAT flits. */
class CCHITXDAT(c: CompactChiParams, p: CacheParams) extends Module {
  require(c.dataBits == p.dataBits)
  require(p.beatCount == 2, "CCHITXDAT currently supports the documented two-beat line")

  val io = IO(new Bundle {
    val task = Flipped(Decoupled(new TaskWithData(p)))
    val dat = Decoupled(new CCHITXDATFlit(c))
    val l2NodeId = Input(UInt(c.downstreamNodeIdBits.W))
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
    when (beat) {
      active := false.B
    }.otherwise {
      beat := true.B
    }
  }

  val firstDataId = Mux(taskReg.task.off(5), 1.U, 0.U)
  val secondDataId = Mux(taskReg.task.off(5), 0.U, 1.U)
  val firstLane = Mux(taskReg.task.off(5), 1.U, 0.U)
  val secondLane = Mux(taskReg.task.off(5), 0.U, 1.U)
  val currentDataId = Mux(beat, secondDataId, firstDataId)
  val currentLane = Mux(beat, secondLane, firstLane)

  if (ProtocolWidths.txnId > c.dbidBits) {
    assert(!active || taskReg.task.txnID < (BigInt(1) << c.dbidBits).U,
      "data response TxnID does not fit Compact CHI upstream DBID width")
  }
  io.dat.valid := active
  io.dat.bits.txnID := taskReg.task.txnID
  io.dat.bits.srcID := io.l2NodeId
  io.dat.bits.tgtID := taskReg.task.srcID
  io.dat.bits.opcode := CompactChiOpcode.Dat.CompData
  val needsCompAck = taskReg.task.opcode === InternalOpcode.ReadShared ||
    taskReg.task.opcode === InternalOpcode.ReadUnique
  io.dat.bits.dbID := Mux(needsCompAck, taskReg.task.dbID, 0.U)
  io.dat.bits.respErr := Mux(taskReg.task.denied, CompactChiRespErr.NDERR,
    Mux(taskReg.task.corrupt, CompactChiRespErr.DERR, CompactChiRespErr.NoError))
  io.dat.bits.resp := taskReg.task.resp
  io.dat.bits.dataSource := 0.U
  io.dat.bits.cBusy := 0.U
  io.dat.bits.dataID := currentDataId
  io.dat.bits.data := taskReg.data.data(currentLane)
  io.dat.bits.traceTag := taskReg.task.upstreamTraceTag
}

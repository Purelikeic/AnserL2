package anserl2

import chisel3._
import chisel3.util._

/** Encodes local downstream Snoop responses. */
class CHITXRSP(d: ChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val task = Flipped(Decoupled(new TaskBundle(p)))
    val rsp = Decoupled(new CHIRSPFlit(d))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
  })

  val active = RegInit(false.B)
  val taskReg = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  io.task.ready := !active
  when (io.task.fire) {
    active := true.B
    taskReg := io.task.bits
  }
  when (io.rsp.fire) {
    active := false.B
  }

  io.rsp.valid := active
  io.rsp.bits.txnID := taskReg.txnID
  io.rsp.bits.srcID := io.l2NodeId
  io.rsp.bits.tgtID := taskReg.srcID
  io.rsp.bits.opcode := taskReg.chiOpcode(4, 0)
  io.rsp.bits.dbID := 0.U
  io.rsp.bits.respErr := Mux(taskReg.denied, CompactChiRespErr.NDERR,
    CompactChiRespErr.NoError)
  io.rsp.bits.resp := taskReg.resp
  io.rsp.bits.fwdState := taskReg.fwdState
  io.rsp.bits.pCrdType := 0.U
  io.rsp.bits.traceTag := false.B
}

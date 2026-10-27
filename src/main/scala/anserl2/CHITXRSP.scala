package anserl2

import chisel3._
import chisel3.util._

/** Encodes local downstream Snoop responses. */
class CHITXRSP(d: ChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val task = Flipped(Decoupled(new TaskBundle(p)))
    val mshrRsp = Flipped(Decoupled(new CHIRSPFlit(d)))
    val rsp = Decoupled(new CHIRSPFlit(d))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
  })

  val active = RegInit(false.B)
  val taskReg = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  val rawReg = RegInit(0.U.asTypeOf(new CHIRSPFlit(d)))
  val rawActive = RegInit(false.B)
  io.task.ready := !active
  io.mshrRsp.ready := !active && !io.task.valid
  when (io.task.fire) {
    active := true.B
    rawActive := false.B
    taskReg := io.task.bits
  }.elsewhen (io.mshrRsp.fire) {
    active := true.B
    rawActive := true.B
    rawReg := io.mshrRsp.bits
  }
  when (io.rsp.fire) {
    active := false.B
  }

  val encoded = Wire(new CHIRSPFlit(d))
  encoded.qos := 0.U
  encoded.cBusy := 0.U
  encoded.tagOp := 0.U
  encoded.txnID := taskReg.txnID
  encoded.srcID := io.l2NodeId
  encoded.tgtID := taskReg.srcID
  encoded.opcode := taskReg.chiOpcode(4, 0)
  encoded.dbID := 0.U
  encoded.respErr := Mux(taskReg.denied, ChiRespErr.NDERR,
    ChiRespErr.NoError)
  encoded.resp := taskReg.resp
  encoded.fwdState := taskReg.fwdState
  encoded.pCrdType := 0.U
  encoded.traceTag := taskReg.traceTag

  io.rsp.valid := active
  io.rsp.bits := Mux(rawActive, rawReg, encoded)
  when (rawActive) {
    io.rsp.bits.srcID := io.l2NodeId
  }
}

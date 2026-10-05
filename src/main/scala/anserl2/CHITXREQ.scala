package anserl2

import chisel3._
import chisel3.util._

/** Encodes an internal MSHR request for the downstream CHI TXREQ channel. */
class CHITXREQ(d: ChiParams, p: CacheParams) extends Module {
  require(d.addrBits == p.addrBits)
  require(p.lineOffsetBits == 6, "TXREQ address reconstruction assumes 64-byte lines")

  val io = IO(new Bundle {
    val task = Flipped(Decoupled(new TaskBundle(p)))
    val req = Decoupled(new CHITXREQFlit(d))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
  })

  val active = RegInit(false.B)
  val taskReg = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  io.task.ready := !active
  when (io.task.fire) {
    active := true.B
    taskReg := io.task.bits
  }
  when (io.req.fire) {
    active := false.B
  }

  io.req.valid := active
  io.req.bits.txnID := taskReg.txnID
  io.req.bits.srcID := io.l2NodeId
  io.req.bits.tgtID := taskReg.tgtID
  io.req.bits.opcode := taskReg.chiOpcode(d.reqOpcodeBits - 1, 0)
  io.req.bits.size := taskReg.size
  io.req.bits.addr := Cat(taskReg.tag, taskReg.set, taskReg.off)
  io.req.bits.ns := false.B
  io.req.bits.order := 0.U
  io.req.bits.memAttr := 0.U
  io.req.bits.expCompAck := taskReg.expCompData
  io.req.bits.allowRetry := taskReg.allowRetry
  io.req.bits.pCrdType := taskReg.pCrdType
  io.req.bits.traceTag := false.B
}

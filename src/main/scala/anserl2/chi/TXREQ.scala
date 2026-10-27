/** *************************************************************************************
 * Copyright (c) 2020-2021 Institute of Computing Technology, Chinese Academy of Sciences
 * Copyright (c) 2020-2021 Peng Cheng Laboratory
 *
 * XiangShan is licensed under Mulan PSL v2.
 * Source: CoupledL2/src/main/scala/coupledL2/tl2chi/TXREQ.scala.
 * *************************************************************************************
 */
package anserl2.chi

import anserl2._
import chisel3._
import chisel3.util._

class TXREQ(d: ChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val pipeReq = Flipped(Decoupled(new TaskBundle(p)))
    val mshrReq = Flipped(Decoupled(new TaskBundle(p)))
    val out = Decoupled(new CHIREQ(d))
    val pipeStatusVec = Input(Vec(5, Valid(new PipeStatusWithCCHI(p))))
    val toReqArb = Output(new TXBlockBundle)
    val block = Output(Bool())
    val queued = Output(UInt(Widths.index(p.mshrCount + 1).W))
    val sliceId = Input(UInt(p.sliceBits.W))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
    val homeNodeId = Input(UInt(d.nodeIdBits.W))
  })

  val queue = Module(new Queue(new TaskBundle(p), p.mshrCount, flow = false))
  io.queued := queue.io.count
  val pipeStatus_s1_s5 = io.pipeStatusVec
  val pipeStatus_s2_s5 = pipeStatus_s1_s5.tail
  val pipeStatus_s2 = pipeStatus_s1_s5(1)
  val s2ReturnCredit = pipeStatus_s2.valid &&
    !(pipeStatus_s2.bits.mshrTask && pipeStatus_s2.bits.txTarget(TxTarget.ChiReq))
  val inflightCnt = PopCount(Cat(pipeStatus_s2_s5.map(s =>
    s.valid && s.bits.mshrTask && s.bits.txTarget(TxTarget.ChiReq)))) +
    1.U - s2ReturnCredit.asUInt + queue.io.count
  assert(inflightCnt <= p.mshrCount.U, "in-flight overflow at TXREQ")
  val noSpace = inflightCnt >= p.mshrCount.U
  io.toReqArb := 0.U.asTypeOf(new TXBlockBundle)
  io.toReqArb.blockMSHRReqEntrance := noSpace
  io.block := noSpace

  queue.io.enq.valid := io.pipeReq.valid || io.mshrReq.valid && !noSpace
  queue.io.enq.bits := Mux(io.pipeReq.valid, io.pipeReq.bits, io.mshrReq.bits)
  io.pipeReq.ready := true.B
  io.mshrReq.ready := !io.pipeReq.valid && !noSpace
  io.out.valid := queue.io.deq.valid
  queue.io.deq.ready := io.out.ready

  val task = queue.io.deq.bits
  val addr = CacheAddress.restore(task.tag, task.set, io.sliceId, 0.U(p.lineOffsetBits.W))
  io.out.bits := 0.U.asTypeOf(new CHIREQ(d))
  io.out.bits.qos := 0.U
  io.out.bits.tgtID := SAM(d.sam).lookup(addr, io.homeNodeId)
  io.out.bits.srcID := io.l2NodeId
  io.out.bits.txnID := task.txnID
  io.out.bits.opcode := task.chiOpcode(d.reqOpcodeBits - 1, 0)
  io.out.bits.size := p.lineOffsetBits.U
  io.out.bits.addr := addr
  io.out.bits.ns := false.B
  io.out.bits.likelyshared := task.likelyShared
  io.out.bits.allowRetry := task.allowRetry
  io.out.bits.order := 0.U
  io.out.bits.pCrdType := task.pCrdType
  io.out.bits.memAttr.allocate := task.memAttr(3)
  io.out.bits.memAttr.cacheable := task.memAttr(2)
  io.out.bits.memAttr.device := task.memAttr(1)
  io.out.bits.memAttr.ewa := task.memAttr(0)
  io.out.bits.snpAttr := true.B
  io.out.bits.expCompAck := task.expCompAck
  io.out.bits.traceTag := task.traceTag
  assert(!io.pipeReq.valid || queue.io.enq.ready, "MainPipe lost its reserved TXREQ slot")
  assert(PopCount(Seq(io.pipeReq.fire, io.mshrReq.fire)) <= 1.U, "multiple TXREQ winners")
  assert(!queue.io.enq.fire || io.pipeReq.fire || io.mshrReq.fire, "TXREQ enqueue has no source")
  assert(!io.mshrReq.fire || queue.io.enq.fire, "MSHR TXREQ accepted without storage")
  assert(!io.out.valid || !io.out.bits.allowRetry || io.out.bits.pCrdType === 0.U,
    "initial TXREQ carries a retry credit type")
}

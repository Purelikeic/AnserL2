package anserl2

import chisel3._
import chisel3.util._

/** Downstream TXREQ boundary with a reserved MainPipe entrance. */
class CHITXREQ(d: ChiParams, p: CacheParams) extends Module {
  require(d.addrBits == p.addrBits)
  require(p.lineOffsetBits == 6, "TXREQ address reconstruction assumes 64-byte lines")

  val io = IO(new Bundle {
    val pipeTask = Flipped(Decoupled(new TaskBundle(p)))
    val task = Flipped(Decoupled(new TaskBundle(p)))
    val pipeStatusVec = Input(Vec(5, Valid(new PipeStatusWithCCHI(p))))
    val block = Output(Bool())
    val queued = Output(UInt(Widths.index(p.mshrCount + 1).W))
    val req = Decoupled(new CHITXREQFlit(d))
    val sliceId = Input(UInt(p.sliceBits.W))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
    val homeNodeId = Input(UInt(d.nodeIdBits.W))
  })

  val queue = Module(new Queue(new TaskBundle(p), p.mshrCount))
  io.queued := queue.io.count
  val s2 = io.pipeStatusVec(1)
  val returnCredit = s2.valid && !(s2.bits.mshrTask && s2.bits.txTarget(TxTarget.ChiReq))
  val inflight = PopCount(io.pipeStatusVec.drop(1).map(s =>
    s.valid && s.bits.mshrTask && s.bits.txTarget(TxTarget.ChiReq))) +&
    1.U - returnCredit.asUInt +& queue.io.count
  val noSpace = inflight >= p.mshrCount.U
  io.block := noSpace

  // MainPipe already owns its queue slot through RequestArb lookahead.
  // Only the direct MSHR entrance may wait here.
  io.pipeTask.ready := true.B
  io.task.ready := !io.pipeTask.valid && !noSpace
  queue.io.enq.valid := io.pipeTask.valid || io.task.valid && !noSpace
  queue.io.enq.bits := Mux(io.pipeTask.valid, io.pipeTask.bits, io.task.bits)

  val task = queue.io.deq.bits
  io.req.valid := queue.io.deq.valid
  queue.io.deq.ready := io.req.ready
  io.req.bits := 0.U.asTypeOf(new CHITXREQFlit(d))
  io.req.bits.txnID := task.txnID
  io.req.bits.srcID := io.l2NodeId
  io.req.bits.opcode := task.chiOpcode(d.reqOpcodeBits - 1, 0)
  io.req.bits.size := p.lineOffsetBits.U
  io.req.bits.addr := CacheAddress.restore(task.tag, task.set, io.sliceId, 0.U(p.lineOffsetBits.W))
  io.req.bits.tgtID := Sam.lookup(d.sam, io.req.bits.addr, io.homeNodeId)
  io.req.bits.memAttr.allocate := task.memAttr(3)
  io.req.bits.memAttr.cacheable := task.memAttr(2)
  io.req.bits.memAttr.device := task.memAttr(1)
  io.req.bits.memAttr.ewa := task.memAttr(0)
  io.req.bits.likelyShared := task.likelyShared
  io.req.bits.expCompAck := task.expCompAck
  io.req.bits.allowRetry := task.allowRetry
  io.req.bits.pCrdType := task.pCrdType
  io.req.bits.traceTag := task.traceTag

  assert(inflight <= p.mshrCount.U, "in-flight overflow at TXREQ")
  assert(!io.pipeTask.valid || queue.io.enq.ready, "MainPipe lost its reserved TXREQ slot")
  assert(PopCount(Seq(io.pipeTask.fire, io.task.fire)) <= 1.U, "multiple TXREQ winners")
  assert(!queue.io.enq.fire || io.pipeTask.fire || io.task.fire, "TXREQ enqueue has no source")
  assert(!io.task.fire || queue.io.enq.fire, "MSHR TXREQ accepted without storage")
  assert(!io.req.valid || !io.req.bits.allowRetry || io.req.bits.pCrdType === 0.U,
    "initial TXREQ carries a retry credit type")
}

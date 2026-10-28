/** *************************************************************************************
 * Copyright (c) 2020-2021 Institute of Computing Technology, Chinese Academy of Sciences
 * Copyright (c) 2020-2021 Peng Cheng Laboratory
 *
 * XiangShan is licensed under Mulan PSL v2.
 * Source: CoupledL2/src/main/scala/coupledL2/tl2chi/TXRSP.scala.
 * *************************************************************************************
 */
package anserl2.chi

import anserl2._
import chisel3._
import chisel3.util._

class TXRSP(val d: ChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val pipeRsp = Flipped(Decoupled(new TaskBundle(p)))
    val mshrRsp = Flipped(Decoupled(new CHIRSP(d)))
    val out = Decoupled(new CHIRSP(d))
    val pipeStatusVec = Input(Vec(5, Valid(new PipeStatusWithCCHI(p))))
    val toReqArb = Output(new TXRSPBlockBundle)
    val block = Output(Bool())
    val queued = Output(UInt(Widths.index(p.mshrCount + 1).W))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
  })
  private val queueDepth = math.max(4, p.mshrCount)
  val queue = Module(new Queue(new CHIRSP(d), queueDepth, flow = false))
  io.queued := queue.io.count
  val pipeStatus_s1_s5 = io.pipeStatusVec
  val pipeStatus_s1_s2 = pipeStatus_s1_s5.take(2)
  val pipeStatus_s2 = pipeStatus_s1_s2.tail
  val pipeStatus_s3_s5 = pipeStatus_s1_s5.drop(2)
  val fromSnoop: PipeStatusWithCCHI => Bool = s => s.channel === TaskChannel.Snp && !s.mshrTask
  val inflightCnt = PopCount(Cat(pipeStatus_s3_s5.map(s =>
    s.valid && s.bits.txTarget(TxTarget.ChiRsp) && (fromSnoop(s.bits) || s.bits.mshrTask)))) +
    PopCount(Cat(pipeStatus_s2.map(s =>
      s.valid && Mux(s.bits.mshrTask, s.bits.txTarget(TxTarget.ChiRsp), fromSnoop(s.bits))))) +
    queue.io.count
  assert(inflightCnt <= queueDepth.U, "in-flight overflow at TXRSP")
  val noSpaceForSnoop = inflightCnt >= queueDepth.U
  val noSpaceForMSHR = inflightCnt >= (queueDepth - 2).U
  io.toReqArb := 0.U.asTypeOf(new TXRSPBlockBundle)
  io.toReqArb.blockSnpReqEntrance := noSpaceForSnoop
  io.toReqArb.blockMSHRReqEntrance := noSpaceForMSHR
  io.block := noSpaceForMSHR

  val pipeActive = RegInit(false.B)
  val pipeReg = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  val pipeTask = Wire(new CHIRSP(d))
  pipeTask := toCHIRSPBundle(pipeReg)
  io.pipeRsp.ready := !pipeActive
  when (io.pipeRsp.fire) {
    pipeActive := true.B
    pipeReg := io.pipeRsp.bits
  }
  when (io.out.fire && pipeActive) {
    pipeActive := false.B
  }
  io.out.valid := pipeActive || (!pipeActive && !io.pipeRsp.valid && queue.io.deq.valid)
  io.out.bits := Mux(pipeActive, pipeTask, queue.io.deq.bits)
  io.out.bits.srcID := io.l2NodeId
  queue.io.deq.ready := !pipeActive && !io.pipeRsp.valid && io.out.ready
  // Slice owns the MainPipe response queue. Keep this copied controller's
  // priority and handshake semantics while forwarding that queue directly;
  // only the raw MSHR response needs an internal queue here.
  queue.io.enq.valid := io.mshrRsp.valid && !noSpaceForSnoop && !noSpaceForMSHR
  queue.io.enq.bits := io.mshrRsp.bits
  io.mshrRsp.ready := !io.pipeRsp.valid && !noSpaceForSnoop && !noSpaceForMSHR && queue.io.enq.ready

  def toCHIRSPBundle(task: TaskBundle): CHIRSP = {
    val rsp = WireInit(0.U.asTypeOf(new CHIRSP(d)))
    rsp.tgtID := task.srcID
    rsp.srcID := io.l2NodeId
    rsp.txnID := task.txnID
    rsp.dbID := task.dbID
    rsp.pCrdType := task.pCrdType
    rsp.opcode := task.chiOpcode(d.rspOpcodeBits - 1, 0)
    rsp.resp := task.resp
    rsp.fwdState := task.fwdState
    rsp.traceTag := task.traceTag
    rsp.respErr := Mux(task.denied, RespErrEncodings.NDERR, RespErrEncodings.OK)
    rsp
  }
}

class TXRSPBlockBundle extends TXDATBlockBundle

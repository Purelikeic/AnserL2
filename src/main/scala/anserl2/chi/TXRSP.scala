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
  val queue = Module(new Queue(new CHIRSP(d), p.mshrCount, flow = false))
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
  assert(inflightCnt <= p.mshrCount.U, "in-flight overflow at TXRSP")
  val noSpaceForSnoop = inflightCnt >= p.mshrCount.U
  val noSpaceForMSHR = inflightCnt >= (p.mshrCount - 2).U
  io.toReqArb := 0.U.asTypeOf(new TXRSPBlockBundle)
  io.toReqArb.blockSnpReqEntrance := noSpaceForSnoop
  io.toReqArb.blockMSHRReqEntrance := noSpaceForMSHR
  io.block := noSpaceForMSHR

  io.out.valid := queue.io.deq.valid
  io.out.bits := queue.io.deq.bits
  queue.io.deq.ready := io.out.ready
  queue.io.enq.valid := io.pipeRsp.valid || io.mshrRsp.valid && !noSpaceForSnoop && !noSpaceForMSHR
  queue.io.enq.bits := Mux(io.pipeRsp.valid, toCHIRSPBundle(io.pipeRsp.bits), io.mshrRsp.bits)
  io.pipeRsp.ready := true.B
  io.mshrRsp.ready := !io.pipeRsp.valid && !noSpaceForSnoop && !noSpaceForMSHR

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

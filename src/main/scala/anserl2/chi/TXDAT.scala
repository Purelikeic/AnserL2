/** *************************************************************************************
 * Copyright (c) 2020-2021 Institute of Computing Technology, Chinese Academy of Sciences
 * Copyright (c) 2020-2021 Peng Cheng Laboratory
 *
 * XiangShan is licensed under Mulan PSL v2.
 * Source: CoupledL2/src/main/scala/coupledL2/tl2chi/TXDAT.scala.
 * *************************************************************************************
 */
package anserl2.chi

import anserl2._
import chisel3._
import chisel3.util._

class TXDAT(val d: ChiParams, p: CacheParams) extends Module with HasCHIOpcodes {
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TaskWithData(p)))
    val out = Decoupled(new CHIDAT(d))
    val l2NodeId = Input(UInt(d.nodeIdBits.W))
    val pipeStatusVec = Input(Vec(5, Valid(new PipeStatusWithCCHI(p))))
    val toReqArb = Output(new TXDATBlockBundle)
    val block = Output(Bool())
  })
  require(d.dataBits == p.dataBits && p.beatCount == 2,
    "CoupledL2 TXDAT requires two data beats of the configured line")
  assert(!io.in.valid || io.in.bits.task.toTXDAT, "txChannel is wrong for TXDAT")

  private val queueDepth = math.max(4, p.mshrCount)
  val queue = Module(new Queue(new TaskBundle(p), queueDepth, flow = true))
  val queueData = Module(new Queue(new DSBlock(p), queueDepth, flow = true))
  queue.io.enq.valid := io.in.valid
  queue.io.enq.bits := io.in.bits.task
  queueData.io.enq.valid := io.in.valid
  queueData.io.enq.bits := io.in.bits.data
  io.in.ready := queue.io.enq.ready && queueData.io.enq.ready

  val pipeStatus_s1_s5 = io.pipeStatusVec
  val pipeStatus_s1_s2 = pipeStatus_s1_s5.take(2)
  val pipeStatus_s2 = pipeStatus_s1_s2.tail
  val pipeStatus_s3_s5 = pipeStatus_s1_s5.drop(2)
  val fromSnoop: PipeStatusWithCCHI => Bool = s =>
    s.channel === TaskChannel.Snp && !s.mshrTask
  val inflightCnt = PopCount(Cat(pipeStatus_s3_s5.map(s =>
    s.valid && s.bits.txTarget(TxTarget.ChiDat) && (fromSnoop(s.bits) || s.bits.mshrTask)))) +
    PopCount(Cat(pipeStatus_s2.map(s =>
      s.valid && Mux(s.bits.mshrTask, s.bits.txTarget(TxTarget.ChiDat), fromSnoop(s.bits))))) +
    queue.io.count
  assert(inflightCnt <= queueDepth.U, "in-flight overflow at TXDAT")
  val noSpaceForSnoop = inflightCnt >= queueDepth.U
  val noSpaceForMSHR = inflightCnt >= (queueDepth - 2).U
  io.toReqArb := 0.U.asTypeOf(new TXDATBlockBundle)
  io.toReqArb.blockSnpReqEntrance := noSpaceForSnoop
  io.toReqArb.blockMSHRReqEntrance := noSpaceForMSHR
  io.block := noSpaceForMSHR

  val beatValids = RegInit(VecInit(Seq.fill(p.beatCount)(false.B)))
  val taskR = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  val dataR = RegInit(0.U.asTypeOf(new DSBlock(p)))
  val taskValid = beatValids.asUInt.orR
  queue.io.deq.ready := !taskValid
  queueData.io.deq.ready := !taskValid
  when (queue.io.deq.fire) {
    beatValids := VecInit(Seq.fill(p.beatCount)(true.B))
    taskR := queue.io.deq.bits
    dataR := queueData.io.deq.bits
  }

  val firstBeat = Mux(taskR.off(5), 1.U, 0.U)
  val secondBeat = Mux(taskR.off(5), 0.U, 1.U)
  val currentBeat = Mux(beatValids(firstBeat), firstBeat, secondBeat)
  val currentData = Mux(currentBeat === 0.U, dataR.data(0), dataR.data(1))
  val currentDataID = Mux(currentBeat === 0.U, 0.U, 2.U)
  when (io.out.fire) {
    beatValids := VecInit((beatValids.asUInt & ~UIntToOH(currentBeat, p.beatCount)).asBools)
  }

  io.out.valid := taskValid
  io.out.bits := 0.U.asTypeOf(new CHIDAT(d))
  io.out.bits.qos := 0.U
  io.out.bits.cBusy := 0.U
  io.out.bits.tagOp := 0.U
  io.out.bits.tag := 0.U
  io.out.bits.tu := 0.U
  io.out.bits.rsvdc := 0.U
  io.out.bits.dataSource := 0.U
  io.out.bits.tgtID := taskR.tgtID
  io.out.bits.srcID := io.l2NodeId
  io.out.bits.txnID := taskR.txnID
  io.out.bits.homeNID := taskR.homeNID
  io.out.bits.dbID := taskR.dbID
  io.out.bits.opcode := taskR.chiOpcode(d.datOpcodeBits - 1, 0)
  io.out.bits.ccID := taskR.off(5, 4)
  io.out.bits.dataID := currentDataID
  io.out.bits.be := Mux(
    (taskR.chiOpcode === DownstreamDataOpcode.CopyBackWrData && taskR.resp === 0.U) ||
      taskR.chiOpcode === DownstreamDataOpcode.WriteDataCancel,
    0.U, Fill(d.byteEnableBits, 1.U(1.W)))
  io.out.bits.data := currentData
  io.out.bits.resp := taskR.resp
  io.out.bits.setFwdState(taskR.fwdState)
  io.out.bits.traceTag := taskR.traceTag
  io.out.bits.respErr := Mux(taskR.corrupt, RespErrEncodings.DERR, RespErrEncodings.OK)
  io.out.bits.dataCheck := anserl2.ChiDataIntegrity.oddParity(currentData, d.dataCheckBits)
  io.out.bits.poison := Fill(d.poisonBits, taskR.corrupt)
}

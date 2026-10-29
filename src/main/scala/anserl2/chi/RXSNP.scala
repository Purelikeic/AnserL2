/** *************************************************************************************
 * Copyright (c) 2020-2021 Institute of Computing Technology, Chinese Academy of Sciences
 * Copyright (c) 2020-2021 Peng Cheng Laboratory
 *
 * XiangShan is licensed under Mulan PSL v2.
 * Source: CoupledL2/src/main/scala/coupledL2/tl2chi/RXSNP.scala.
 * *************************************************************************************
 */
package anserl2.chi

import anserl2._
import chisel3._
import chisel3.util._

class RXSNP(d: ChiParams, p: CacheParams, lCreditNum: Int = 4) extends Module {
  val io = IO(new Bundle {
    val rxsnp = Flipped(Decoupled(new CHISNP(d)))
    val task = Decoupled(new TaskBundle(p))
    val msInfo = Input(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
    val wbbInfo = Input(Vec(p.wbbReserved, Valid(new WBBInfo(p))))
    val nestedPending = Output(Valid(UInt(p.mshrBits.W)))
    val queued = Output(UInt(2.W))
  })

  val rxsnp = Wire(Decoupled(new CHISNP(d)))
  val queue = Module(new Queue(new CHISNP(d), 2, flow = false))
  rxsnp.valid := queue.io.deq.valid
  rxsnp.bits := queue.io.deq.bits
  queue.io.enq.valid := io.rxsnp.valid
  queue.io.enq.bits := io.rxsnp.bits
  io.rxsnp.ready := queue.io.enq.ready
  io.queued := queue.io.count

  val fullAddress = Cat(rxsnp.bits.addr, 0.U(3.W))
  val tag = CacheAddress.tag(fullAddress, p)
  val set = CacheAddress.set(fullAddress, p)
  val previousRepl = RegNext(VecInit(io.msInfo.map(s => s.valid && s.bits.wReplResp)),
    VecInit(Seq.fill(p.mshrCount)(false.B)))
  val reqBlockSnpMask = VecInit(io.msInfo.map(s =>
    s.valid && s.bits.set === set && s.bits.tag === tag &&
      (s.bits.wGrantFirst || s.bits.aliasTask && !s.bits.wRprobeAckLast) &&
      (s.bits.blockRefill || s.bits.wReleaseAck) && !s.bits.willFree)).asUInt
  val reqBlockSnp = reqBlockSnpMask.orR
  val cmoBlockSnpMask = VecInit(io.msInfo.map(s =>
    s.valid && s.bits.dirHit && s.bits.meta.state =/= CacheState.I &&
      !s.bits.sCmoResp && (!s.bits.sVictimReq || !s.bits.wRprobeAckLast || !s.bits.sCmoMetaW) &&
      !s.bits.willFree)).asUInt
  val cmoBlockSnp = cmoBlockSnpMask.orR
  val replaceBlockSnpMask = VecInit(io.msInfo.map(s =>
    s.valid && s.bits.set === set && s.bits.metaTag === tag && !s.bits.dirHit &&
      s.bits.meta.state =/= CacheState.I && s.bits.sCmoResp && s.bits.wReplResp &&
      (!s.bits.wRprobeAckLast || s.bits.wVictimResp || !RegNext(s.bits.wReplResp)) &&
      !s.bits.willFree)).asUInt
  val replaceBlockSnp = replaceBlockSnpMask.orR
  val replaceNestSnpMask = VecInit(io.msInfo.map(s =>
    s.valid && s.bits.set === set && s.bits.metaTag === tag &&
      (!s.bits.dirHit || !s.bits.sCmoResp) && s.bits.meta.state =/= CacheState.I &&
      (!s.bits.sVictimReq || s.bits.wVictimResp) &&
      RegNext(s.bits.wReplResp) && s.bits.wRprobeAckLast && !s.bits.wReleaseAck)).asUInt
  val releaseToInvalNestSnpMask = replaceNestSnpMask & VecInit(io.msInfo.map(s => !s.bits.victimToClean)).asUInt
  val releaseToCleanNestSnpMask = replaceNestSnpMask & VecInit(io.msInfo.map(_.bits.victimToClean)).asUInt
  val replaceDataMask = VecInit(io.msInfo.map(_.bits.replaceData)).asUInt
  val nestMeta = VecInit(io.msInfo.map(_.bits.meta.asUInt.asTypeOf(new MetaSnapshot(p))))
  val replaceNestSnpMeta = Mux1H(replaceNestSnpMask.asBools, nestMeta)
  val nestId = PriorityEncoder(replaceNestSnpMask)
  val nestInfo = io.msInfo(nestId).bits
  val wbfBlock = io.wbbInfo.map(s => s.valid && s.bits.set === set && s.bits.tag === tag)
    .fold(false.B)(_ || _)
  val victimWritebackBlock = io.msInfo.map(s =>
    s.valid && s.bits.set === set && s.bits.metaTag === tag &&
      s.bits.sVictimReq && !s.bits.wVictimResp && !s.bits.willFree).fold(false.B)(_ || _)
  val conflict = reqBlockSnp || replaceBlockSnp || cmoBlockSnp || wbfBlock || victimWritebackBlock
  assert(!rxsnp.valid || PopCount(replaceNestSnpMask) <= 1.U, "multiple replace nest snoop")

  val task = WireInit(0.U.asTypeOf(new TaskBundle(p)))
  task.channel := TaskChannel.Snp
  task.tag := tag
  task.set := set
  task.off := fullAddress(5, 0)
  task.opcode := InternalOpcode.Snoop
  task.size := p.lineOffsetBits.U
  task.srcID := rxsnp.bits.srcID
  task.txnID := rxsnp.bits.txnID
  task.traceTag := rxsnp.bits.traceTag
  task.chiOpcode := rxsnp.bits.opcode
  task.fwdNID := rxsnp.bits.fwdNID
  task.fwdTxnID := rxsnp.bits.fwdTxnID
  task.retToSrc := rxsnp.bits.retToSrc
  task.wayMask := Fill(p.ways, 1.U(1.W))
  task.snpHitVictim := replaceNestSnpMask.orR
  task.snpHitVictimIdx := nestId
  task.snpHitVictimMeta := replaceNestSnpMeta
  task.snpHitVictimToClean := nestInfo.victimToClean
  task.snpHitVictimWithData := replaceDataMask(nestId)
  task.way := nestInfo.way
  val fwdSnoop = rxsnp.bits.opcode === DownstreamSnoopOpcode.SnpSharedFwd ||
    rxsnp.bits.opcode === DownstreamSnoopOpcode.SnpCleanFwd ||
    rxsnp.bits.opcode === DownstreamSnoopOpcode.SnpOnceFwd ||
    rxsnp.bits.opcode === DownstreamSnoopOpcode.SnpNotSharedDirtyFwd ||
    rxsnp.bits.opcode === DownstreamSnoopOpcode.SnpPreferUniqueFwd ||
    rxsnp.bits.opcode === DownstreamSnoopOpcode.SnpUniqueFwd
  task.txTarget := Mux(fwdSnoop,
    ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat) | (1 << TxTarget.Dct)).U,
    ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat)).U)
  task.param := 0.U
  task.sourceId := 0.U
  task.bufIdx := 0.U
  task.needProbeAckData := false.B
  task.aliasTask := false.B
  task.useProbeData := false.B
  task.mshrRetry := false.B
  task.readProbeDataDown := false.B
  task.isKeyword := false.B
  task.needHint := false.B
  task.dirty := false.B
  task.metaWen := false.B
  task.tagWen := false.B
  task.dsWen := false.B
  task.replTask := false.B
  task.cmoTask := false.B
  task.reqSource := 0.U
  task.mergeA := false.B
  task.aMergeTask := 0.U.asTypeOf(new MergeTaskSnapshot(p))
  task.snpHitRelease := replaceNestSnpMask.orR
  task.snpHitReleaseToInval := releaseToInvalNestSnpMask.orR
  task.snpHitReleaseToClean := releaseToCleanNestSnpMask.orR
  task.snpHitReleaseWithData := (replaceNestSnpMask & replaceDataMask).orR
  task.snpHitReleaseIdx := nestId
  task.snpHitReleaseMeta := replaceNestSnpMeta

  val supportedSnoop = Seq(
    DownstreamSnoopOpcode.SnpShared, DownstreamSnoopOpcode.SnpClean,
    DownstreamSnoopOpcode.SnpOnce, DownstreamSnoopOpcode.SnpNotSharedDirty,
    DownstreamSnoopOpcode.SnpUnique, DownstreamSnoopOpcode.SnpPreferUnique,
    DownstreamSnoopOpcode.SnpUniqueStash, DownstreamSnoopOpcode.SnpStashShared,
    DownstreamSnoopOpcode.SnpStashUnique, DownstreamSnoopOpcode.SnpCleanShared,
    DownstreamSnoopOpcode.SnpCleanInvalid, DownstreamSnoopOpcode.SnpMakeInvalid,
    DownstreamSnoopOpcode.SnpMakeInvalidStash, DownstreamSnoopOpcode.SnpQuery,
    DownstreamSnoopOpcode.SnpSharedFwd, DownstreamSnoopOpcode.SnpCleanFwd,
    DownstreamSnoopOpcode.SnpOnceFwd, DownstreamSnoopOpcode.SnpNotSharedDirtyFwd,
    DownstreamSnoopOpcode.SnpPreferUniqueFwd, DownstreamSnoopOpcode.SnpUniqueFwd
  ).map(rxsnp.bits.opcode === _).reduce(_ || _)
  assert(!(rxsnp.valid && !supportedSnoop), "unsupported downstream Snoop opcode")

  val held = RegInit(false.B)
  val heldTask = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  io.task.valid := held || rxsnp.valid && !conflict
  io.task.bits := Mux(held, heldTask, task)
  when (io.task.valid && !io.task.ready && !held) { held := true.B; heldTask := task }
  when (io.task.fire) { held := false.B }
  rxsnp.ready := io.task.ready && !conflict
  queue.io.deq.ready := rxsnp.ready

  val cmoVictimBlocked = io.msInfo.map(s =>
    s.valid && s.bits.dirHit && s.bits.meta.state =/= CacheState.I && !s.bits.sCmoResp &&
      (!s.bits.sVictimReq || !s.bits.wRprobeAckLast || !s.bits.sCmoMetaW)).fold(false.B)(_ || _)
  io.nestedPending.valid := Mux(held, heldTask.snpHitVictim,
    rxsnp.valid && replaceNestSnpMask.orR && !cmoVictimBlocked && !wbfBlock)
  io.nestedPending.bits := Mux(held, heldTask.snpHitVictimIdx, nestId)
}

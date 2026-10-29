/** *************************************************************************************
 * Copyright (c) 2020-2021 Institute of Computing Technology, Chinese Academy of Sciences
 * Copyright (c) 2020-2021 Peng Cheng Laboratory
 *
 * XiangShan is licensed under Mulan PSL v2.
 * You can use this software according to the terms and conditions of the Mulan PSL v2.
 * You may obtain a copy of Mulan PSL v2 at:
 * http://license.coscl.org.cn/MulanPSL2
 *
 * THIS SOFTWARE IS PROVIDED ON AN "AS IS" BASIS, WITHOUT WARRANTIES OF ANY KIND,
 * EITHER EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO NON-INFRINGEMENT,
 * MERCHANTABILITY OR FIT FOR A PARTICULAR PURPOSE.
 *
 * See the Mulan PSL v2 for more details.
 * *************************************************************************************
 */

package anserl2.chi

import chisel3._
import chisel3.util._
import anserl2._

/** CoupledL2 kunminghu-v2@101b795, with field/port mappings.
  * SPEC: IHI0050E.b §2.2.2 and §13.10.17: SNP fields and opcodes.
  * Internal task offers are revocable; the input queue owns the flit.
  */
class RXSNPCore(d: ChiParams, p: CacheParams, lCreditNum: Int = 4) extends Module {
  val io = IO(new Bundle() {
    val rxsnp = Flipped(DecoupledIO(new CHISNP(d)))
    val task = DecoupledIO(new TaskBundle(p))
    val msInfo = Vec(p.mshrCount, Flipped(ValidIO(new MSHRInfo(p))))
    // adapter-only ports; no additional buffering or handshake state.
    val extraBlock = Input(Bool())
    val headValid = Output(Bool())
    val queued = Output(UInt(2.W))
  })

  val rxsnp = Wire(io.rxsnp.cloneType)
  val queue = Module(new Queue(io.rxsnp.bits.cloneType, 2, flow = false))
  rxsnp <> queue.io.deq
  queue.io.enq <> io.rxsnp
  val task = Wire(new TaskBundle(p))
  io.headValid := rxsnp.valid
  io.queued := queue.io.count

  /**
    * When should an MSHR with Acquire address of X block/nest an incoming snoop with address X?
    *
    * 1. Before MSHR receives the first beat of CompData, snoop should be **nested** because snoop has higher priority
    *    than request according to CHI spec.
    * 2. After MSHR receives the first beat of CompData, and before L2 receives GrantAck from L1, snoop of X should be
    *    **blocked**, because a slave should not issue a Probe if there is a pending GrantAck on the block according
    *    to TileLink spec.
    * 3. Before MSHR sends out WriteBackFull/Evict to write refilled data into DS, snoop should be **blocked**, Because
    *    the snooped block is still in RefillBuffer rather than DS.
    * 4. After MSHR sends out WriteBackFull/Evict and write refilled data into DS, snoop should be **nested**, still
    *    because snoop has higher priority than request.
    * 5. Before MSHR completes Probe to L1 for alias replacing, snoop should be **blocked*.
    */
  val reqBlockSnpMask = VecInit(io.msInfo.map(s =>
      s.valid && s.bits.set === task.set && s.bits.tag === task.tag && (
      s.bits.wGrantFirst || // See [2], [3] above with 's.bits.blockRefill'
      s.bits.aliasTask && !s.bits.wRprobeAckLast // See [5] above
    ) && (s.bits.blockRefill || s.bits.wReleaseAck) && !s.bits.willFree
  )).asUInt
  val reqBlockSnp = reqBlockSnpMask.orR

  /**
    * When should an MSHR that is going to replace cacheline Y block/nest an incoming snoop with address Y?
    *
    * 1. After MSHR decides which way to replace but before MSHR finished all the rProbes, the incoming snoop of Y
    *    should be **blocked**, because Once the Probe is issued the slave should not issue further Probes on the block
    *    until it receives a ProbeAck.
    * 2. After MSHR receives all the ProbeAcks of rProbe, the snoop of Y should be nested.
    * 3. In CMO transactions (reusing some replacing datapathes), before MSHR finishing all the rProbes and sending
    *    release tasks to MainPipe (DS write was done in release tasks on MainPipe), the incoming snoop of Y should
    *    be **blocked**.
    */
  val cmoBlockSnpMask = VecInit(io.msInfo.map(s =>
    s.valid && s.bits.dirHit && (s.bits.meta.state =/= CacheState.I) &&
    !s.bits.sCmoResp && (!s.bits.sRelease || !s.bits.wRprobeAckLast || !s.bits.sCmoMetaW) &&
    !s.bits.willFree
  )).asUInt
  val cmoBlockSnp = cmoBlockSnpMask.orR
  val replaceBlockSnpMask = VecInit(io.msInfo.map(s =>
    s.valid && s.bits.set === task.set && s.bits.metaTag === task.tag && !s.bits.dirHit && (s.bits.meta.state =/= CacheState.I) &&
    s.bits.sCmoResp && s.bits.wReplResp && (!s.bits.wRprobeAckLast || s.bits.wReleaseAck || !RegNext(s.bits.wReplResp)) &&
    !s.bits.willFree
  )).asUInt
  val replaceBlockSnp = replaceBlockSnpMask.orR

  // '!s.bits.dirHit'     : Nesting a Cache Replacement subsequent release
  // '!s.bits.sCmoResp'  : Nesting a CMO subsequent release
  val replaceNestSnpMask = VecInit(io.msInfo.map(s =>
      s.valid && s.bits.set === task.set && s.bits.metaTag === task.tag &&
      (!s.bits.dirHit || !s.bits.sCmoResp) && s.bits.meta.state =/= CacheState.I &&
      RegNext(s.bits.wReplResp) && s.bits.wRprobeAckLast && !s.bits.wReleaseAck
    )).asUInt
  val releaseToInvalNestSnpMask = replaceNestSnpMask & VecInit(io.msInfo.map(s =>
      !s.bits.victimToClean
    )).asUInt
  val releaseToCleanNestSnpMask = replaceNestSnpMask & VecInit(io.msInfo.map(s =>
      s.bits.victimToClean
    )).asUInt
  val replaceDataMask = VecInit(io.msInfo.map(_.bits.replaceData)).asUInt

  val replaceNestSnpMeta = ParallelOR(io.msInfo.zip(replaceNestSnpMask.asBools).map { case (ms, hit) => {
    Mux(hit, ms.bits.meta, 0.U.asTypeOf(new MetaEntry(p)))
  }})

  assert(!rxsnp.valid || PopCount(replaceNestSnpMask) <= 1.U, "multiple replace nest snoop")

  task := fromSnpToTaskBundle(rxsnp.bits)

  val stall = reqBlockSnp || replaceBlockSnp || cmoBlockSnp || io.extraBlock // adapter-only
  io.task.valid := rxsnp.valid && !stall
  io.task.bits := task
  rxsnp.ready := io.task.ready && !stall

  val stallCnt = RegInit(0.U(64.W))
  when(rxsnp.fire) {
    stallCnt := 0.U
  }.elsewhen(rxsnp.valid && !rxsnp.ready) {
    stallCnt := stallCnt + 1.U
  }

  val STALL_CNT_MAX = 28000.U
  assert(stallCnt <= STALL_CNT_MAX,
    "stallCnt full! maybe there is a deadlock! addr => 0x%x req_opcode => %d txn_id => %d",
    rxsnp.bits.addr, rxsnp.bits.opcode, rxsnp.bits.txnID)

  assert(!(stall && rxsnp.fire))

  // Local replacement for utility.ParallelOR; preserves the bitwise OR.
  private def ParallelOR[T <: Data](values: Seq[T]): T =
    values.map(_.asUInt).reduce(_ | _).asTypeOf(values.head.cloneType)

  def fromSnpToTaskBundle(snp: CHISNP): TaskBundle = {
    val task = WireInit(0.U.asTypeOf(new TaskBundle(p)))
    task.channel := "b010".U
    // Addr in CHI SNP channel has 3 fewer bits than full address
    val snpFullAddr = Cat(snp.addr, 0.U(3.W))
    task.tag := CacheAddress.tag(snpFullAddr, p)
    task.set := CacheAddress.set(snpFullAddr, p)
    task.off := snpFullAddr(p.lineOffsetBits - 1, 0)
    task.alias := 0.U
    task.vaddr := 0.U
    task.isKeyword := false.B
    // task.opcode := snp.opcode
    task.param := 0.U
    task.size := p.lineOffsetBits.U
    task.sourceId := 0.U
    task.bufIdx := 0.U
    task.needProbeAckData := false.B
    task.mshrTask := false.B
    task.mshrId := 0.U
    task.aliasTask := false.B
    task.useProbeData := false.B
    task.mshrRetry := false.B
    task.fromL2pft := false.B
    task.needHint := false.B
    task.dirty := false.B
    task.way := 0.U
    task.meta := 0.U.asTypeOf(new MetaSnapshot(p))
    task.metaWen := false.B
    task.tagWen := false.B
    task.dsWen := false.B
    task.wayMask := Fill(p.ways, "b1".U)
    task.reqSource := 0.U
    task.replTask := false.B
    task.mergeA := false.B
    task.aMergeTask := 0.U.asTypeOf(new MergeTaskSnapshot(p))
    task.snpHitRelease := replaceNestSnpMask.orR
    task.snpHitReleaseToInval := releaseToInvalNestSnpMask.orR
    task.snpHitReleaseToClean := releaseToCleanNestSnpMask.orR
    task.snpHitReleaseWithData := (replaceNestSnpMask & replaceDataMask).orR
    task.snpHitReleaseIdx := PriorityEncoder(replaceNestSnpMask)
    task.snpHitReleaseMeta := replaceNestSnpMeta.asUInt.asTypeOf(new MetaSnapshot(p))
    task.tgtID := 0.U // TODO
    task.srcID := snp.srcID
    task.txnID := snp.txnID
    task.dbID := 0.U
    task.fwdNID := snp.fwdNID
    task.fwdTxnID := snp.fwdTxnID
    task.chiOpcode := snp.opcode
    task.pCrdType := 0.U
    task.retToSrc := snp.retToSrc
    task.traceTag := snp.traceTag
    task
  }

}

/** AnserL2 port/TaskBundle adapter; no state is added at the task output. */
class RXSNP(val d: ChiParams, p: CacheParams, lCreditNum: Int = 4) extends Module with HasCHIOpcodes {
  val io = IO(new Bundle {
    val rxsnp = Flipped(Decoupled(new CHISNP(d)))
    val task = Decoupled(new TaskBundle(p))
    val msInfo = Input(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
    val wbbInfo = Input(Vec(p.wbbReserved, Valid(new WBBInfo(p))))
    val nestedPending = Output(Valid(UInt(p.mshrBits.W)))
    val queued = Output(UInt(2.W))
  })
  val core = Module(new RXSNPCore(d, p, lCreditNum))
  core.io.rxsnp <> io.rxsnp
  core.io.msInfo := io.msInfo
  io.task <> core.io.task
  io.queued := core.io.queued

  // adapter-only: compare against the queue head, including when task.valid is low.
  val task = core.io.task.bits
  val wbfBlock = io.wbbInfo.map(s => s.valid && s.bits.set === task.set && s.bits.tag === task.tag)
    .fold(false.B)(_ || _)
  val cmoVictimBlocked = io.msInfo.map(s =>
    s.valid && s.bits.dirHit && s.bits.meta.state =/= CacheState.I && !s.bits.sCmoResp &&
      (!s.bits.sRelease || !s.bits.wRprobeAckLast || !s.bits.sCmoMetaW)).fold(false.B)(_ || _)
  core.io.extraBlock := wbfBlock || cmoVictimBlocked

  // WBB conflicts block delivery; they do not release the nested MSHR reservation.
  io.nestedPending.valid := core.io.headValid && task.snpHitRelease && !cmoVictimBlocked
  io.nestedPending.bits := task.snpHitReleaseIdx

  // AnserL2 names the reference release owner a victim; both aliases are retained.
  io.task.bits.opcode := InternalOpcode.Snoop
  io.task.bits.snpHitVictim := task.snpHitRelease
  io.task.bits.snpHitVictimIdx := task.snpHitReleaseIdx
  io.task.bits.snpHitVictimMeta := task.snpHitReleaseMeta
  io.task.bits.snpHitVictimToClean := task.snpHitReleaseToClean
  io.task.bits.snpHitVictimWithData := task.snpHitReleaseWithData
  io.task.bits.way := io.msInfo(task.snpHitReleaseIdx).bits.way
  io.task.bits.txTarget := Mux(isSnpXFwd(task.chiOpcode),
    ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat) | (1 << TxTarget.Dct)).U,
    ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat)).U)

  // SPEC: IHI0050E.b §13.10.17, Table 13-15; retain the existing supported profile guard.
  val supportedSnoop = Seq(SnpShared, SnpClean, SnpOnce, SnpNotSharedDirty,
    SnpUnique, SnpPreferUnique, SnpUniqueStash, SnpStashShared, SnpStashUnique,
    SnpCleanShared, SnpCleanInvalid, SnpMakeInvalid, SnpMakeInvalidStash, SnpQuery,
    SnpSharedFwd, SnpCleanFwd, SnpOnceFwd, SnpNotSharedDirtyFwd, SnpPreferUniqueFwd, SnpUniqueFwd)
    .map(task.chiOpcode === _).reduce(_ || _)
  assert(!(core.io.headValid && !supportedSnoop), "unsupported downstream Snoop opcode")
}

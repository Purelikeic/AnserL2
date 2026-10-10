package anserl2

import chisel3._
import chisel3.util._

/** Receives downstream CHI snoops and converts them into Slice tasks. */
class CHIRXSNP(d: ChiParams, p: CacheParams) extends Module {
  require(d.addrBits == p.addrBits)

  val io = IO(new Bundle {
    val snp = Flipped(Decoupled(new CHISNPFlit(d)))
    val task = Decoupled(new TaskBundle(p))
    val msInfo = Input(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
    val wbbInfo = Input(Vec(p.wbbReserved, Valid(new WBBInfo(p))))
    val nestedPending = Output(Valid(UInt(p.mshrBits.W)))
    val queued = Output(UInt(2.W))
  })

  val queue = Module(new Queue(new CHISNPFlit(d), 2, flow = false))
  queue.io.enq <> io.snp
  io.queued := queue.io.count

  val fullAddress = Cat(queue.io.deq.bits.addr, 0.U(3.W))
  val tag = CacheAddress.tag(fullAddress, p)
  val set = CacheAddress.set(fullAddress, p)
  val previousRepl = RegNext(VecInit(io.msInfo.map(s => s.valid && s.bits.wReplResp)),
    VecInit(Seq.fill(p.mshrCount)(false.B)))
  val reqBlock = io.msInfo.map(s => s.valid && !s.bits.willFree &&
    s.bits.set === set && s.bits.tag === tag &&
    (s.bits.wGrantFirst || s.bits.aliasTask && !s.bits.wRsnoopAckLast) &&
    (s.bits.blockRefill || s.bits.wReleaseAck)).reduce(_ || _)
  val cmoBlock = io.msInfo.map(s => s.valid && !s.bits.willFree && s.bits.dirHit &&
    s.bits.meta.state =/= CacheState.I && !s.bits.sCmoResp &&
    (!s.bits.sRelease || !s.bits.wRsnoopAckLast || !s.bits.sCmoMetaW)).reduce(_ || _)
  val replaceBlock = io.msInfo.zipWithIndex.map { case (s, i) =>
    s.valid && !s.bits.willFree && s.bits.set === set && s.bits.metaTag === tag &&
      !s.bits.dirHit && s.bits.meta.state =/= CacheState.I && s.bits.sCmoResp &&
      s.bits.wReplResp && (!s.bits.wRsnoopAckLast || s.bits.wReleaseAck || !previousRepl(i) ||
        s.bits.meta.state === CacheState.UD && !s.bits.replaceData)
  }.reduce(_ || _)
  val nestMask = VecInit(io.msInfo.zipWithIndex.map { case (s, i) =>
    s.valid && s.bits.set === set && s.bits.metaTag === tag &&
      (!s.bits.dirHit || !s.bits.sCmoResp) && s.bits.meta.state =/= CacheState.I &&
      previousRepl(i) && s.bits.wRsnoopAckLast && !s.bits.wReleaseAck &&
      (s.bits.meta.state =/= CacheState.UD || s.bits.replaceData)
  })
  val nestId = PriorityEncoder(nestMask)
  val nestInfo = io.msInfo(nestId).bits
  val wbfBlock = io.wbbInfo.map(s => s.valid && s.bits.set === set &&
    s.bits.tag === tag).reduce(_ || _)
  val conflict = reqBlock || cmoBlock || replaceBlock || wbfBlock
  assert(!queue.io.deq.valid || PopCount(nestMask) <= 1.U, "multiple nested Snoop owners")

  val task = Wire(new TaskBundle(p))
  task := 0.U.asTypeOf(new TaskBundle(p))
  task.tag := tag
  task.set := set
  task.off := fullAddress(5, 0)
  task.channel := TaskChannel.Snp
  task.opcode := InternalOpcode.Snoop
  task.size := 6.U
  task.srcID := queue.io.deq.bits.srcID
  task.txnID := queue.io.deq.bits.txnID
  task.traceTag := queue.io.deq.bits.traceTag
  task.chiOpcode := queue.io.deq.bits.opcode
  task.fwdNID := queue.io.deq.bits.fwdNID
  task.fwdTxnID := queue.io.deq.bits.fwdTxnID
  task.retToSrc := queue.io.deq.bits.retToSrc
  task.wayMask := Fill(p.ways, 1.U(1.W))
  task.snpHitRelease := nestMask.asUInt.orR
  task.snpHitReleaseIdx := nestId
  task.snpHitReleaseMeta := nestInfo.meta.asUInt.asTypeOf(new MetaSnapshot(p))
  task.snpHitReleaseToClean := nestInfo.releaseToClean
  task.snpHitReleaseWithData := nestInfo.replaceData
  task.way := nestInfo.way
  val fwdSnoop = queue.io.deq.bits.opcode === DownstreamSnoopOpcode.SnpSharedFwd ||
    queue.io.deq.bits.opcode === DownstreamSnoopOpcode.SnpCleanFwd ||
    queue.io.deq.bits.opcode === DownstreamSnoopOpcode.SnpOnceFwd ||
    queue.io.deq.bits.opcode === DownstreamSnoopOpcode.SnpNotSharedDirtyFwd ||
    queue.io.deq.bits.opcode === DownstreamSnoopOpcode.SnpPreferUniqueFwd ||
    queue.io.deq.bits.opcode === DownstreamSnoopOpcode.SnpUniqueFwd
  task.txTarget := Mux(fwdSnoop,
    ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat) | (1 << TxTarget.Dct)).U,
    ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat)).U)

  // DVM and reserved Snoop opcodes are not supported and must never enter
  // the pipeline (Plan 5: unsupported opcodes assert).
  val supportedSnoop = DownstreamSnoopTable.isFwded(queue.io.deq.bits.opcode) ||
    Seq(DownstreamSnoopOpcode.SnpShared, DownstreamSnoopOpcode.SnpClean,
      DownstreamSnoopOpcode.SnpOnce, DownstreamSnoopOpcode.SnpNotSharedDirty,
      DownstreamSnoopOpcode.SnpUnique, DownstreamSnoopOpcode.SnpPreferUnique,
      DownstreamSnoopOpcode.SnpUniqueStash, DownstreamSnoopOpcode.SnpStashShared,
      DownstreamSnoopOpcode.SnpStashUnique, DownstreamSnoopOpcode.SnpCleanShared,
      DownstreamSnoopOpcode.SnpCleanInvalid, DownstreamSnoopOpcode.SnpMakeInvalid,
      DownstreamSnoopOpcode.SnpMakeInvalidStash, DownstreamSnoopOpcode.SnpQuery)
    .map(queue.io.deq.bits.opcode === _).reduce(_ || _)
  assert(!(queue.io.deq.valid && !supportedSnoop), "unsupported downstream Snoop opcode")
  val held = RegInit(false.B)
  val heldTask = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  io.task.valid := held || queue.io.deq.valid && !conflict
  io.task.bits := Mux(held, heldTask, task)
  when (io.task.valid && !io.task.ready && !held) {
    held := true.B
    heldTask := task
  }
  when (io.task.fire) { held := false.B }
  queue.io.deq.ready := io.task.fire
  // Lock from the raw nesting window, independent of willFree. Feeding the
  // release lookahead back into this reservation would create a cycle.
  // A CMO blocked before release must still be allowed to issue its WBF.
  val cmoBeforeRelease = io.msInfo.map(s => s.valid && s.bits.dirHit &&
    s.bits.meta.state =/= CacheState.I && !s.bits.sCmoResp &&
    (!s.bits.sRelease || !s.bits.wRsnoopAckLast || !s.bits.sCmoMetaW)).reduce(_ || _)
  io.nestedPending.valid := Mux(held, heldTask.snpHitRelease,
    queue.io.deq.valid && nestMask.asUInt.orR && !cmoBeforeRelease && !wbfBlock)
  io.nestedPending.bits := Mux(held, heldTask.snpHitReleaseIdx, nestId)
}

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
  })

  val queue = Module(new Queue(new CHISNPFlit(d), 2, flow = false))
  queue.io.enq <> io.snp

  val fullAddress = Cat(queue.io.deq.bits.addr, 0.U(3.W))
  val tag = fullAddress(d.addrBits - 1, p.lineOffsetBits + p.setBits)
  val set = fullAddress(p.lineOffsetBits + p.setBits - 1, p.lineOffsetBits)
  val conflict = io.msInfo.map(info => info.valid && !info.bits.willFree &&
    info.bits.set === set && info.bits.tag === tag).reduce(_ || _) ||
    // A line owned by a pending upstream WriteBackFull is undrained: the
    // WriteBackBuffer holds the latest copy, so hold the Snoop until the
    // drain lands it in DataStorage.
    io.wbbInfo.map(info => info.valid &&
      info.bits.set === set && info.bits.tag === tag).reduce(_ || _)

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
  task.chiOpcode := queue.io.deq.bits.opcode
  task.fwdNID := queue.io.deq.bits.fwdNID
  task.fwdTxnID := queue.io.deq.bits.fwdTxnID
  task.retToSrc := queue.io.deq.bits.retToSrc
  task.wayMask := Fill(p.ways, 1.U(1.W))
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
  io.task.valid := queue.io.deq.valid && !conflict
  io.task.bits := task
  queue.io.deq.ready := io.task.ready && !conflict
}

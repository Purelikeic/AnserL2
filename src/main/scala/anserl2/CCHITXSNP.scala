package anserl2

import chisel3._
import chisel3.util._

/** Sends an MSHR-generated snoop to the upstream L1D. */
class CCHITXSNP(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val task = Flipped(Decoupled(new CCHISnoopTask(c)))
    val snp = Decoupled(new CCHISNPFlit(c))
    val l2NodeId = Input(UInt(c.downstreamNodeIdBits.W))
  })

  io.snp.valid := io.task.valid
  io.task.ready := io.snp.ready
  io.snp.bits.txnID := io.task.bits.snoopTxnID
  io.snp.bits.srcID := io.l2NodeId
  io.snp.bits.tgtID := io.task.bits.targetID
  io.snp.bits.opcode := io.task.bits.chiOpcode
  io.snp.bits.addr := io.task.bits.address(c.addrBits - 1, 3)
  io.snp.bits.ns := false.B
  io.snp.bits.traceTag := io.task.bits.traceTag
}

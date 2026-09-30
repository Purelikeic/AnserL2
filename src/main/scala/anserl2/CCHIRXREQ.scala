package anserl2

import chisel3._
import chisel3.util._

/** Converts Compact CHI RXREQ and local prefetch requests into TaskBundle. */
class CCHIRXREQ(c: CompactChiParams, p: CacheParams) extends Module {
  require(c.addrBits == p.addrBits, "Compact CHI and cache address widths must match")

  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new CCHIREQ(c, p)))
    val vaddr = Input(UInt(ProtocolWidths.vaddr.W))
    val prefetchTask = Flipped(Decoupled(new PrefetchReq(p)))
    val task = Decoupled(new TaskBundle(p))
  })

  val reqTask = Wire(new TaskBundle(p))
  reqTask := 0.U.asTypeOf(new TaskBundle(p))
  reqTask.tag := io.req.bits.addr(c.addrBits - 1, p.lineOffsetBits + p.setBits)
  reqTask.set := io.req.bits.addr(p.lineOffsetBits + p.setBits - 1, p.lineOffsetBits)
  reqTask.off := io.req.bits.addr(5, 0)
  reqTask.channel := TaskChannel.Req
  reqTask.opcode := MuxLookup(io.req.bits.opcode, InternalOpcode.ReadOnce)(Seq(
    CompactChiOpcode.Req.ReadOnce -> InternalOpcode.ReadOnce,
    CompactChiOpcode.Req.ReadShared -> InternalOpcode.ReadShared,
    CompactChiOpcode.Req.ReadUnique -> InternalOpcode.ReadUnique,
    CompactChiOpcode.Req.MakeUnique -> InternalOpcode.MakeUnique,
    CompactChiOpcode.Req.CleanShared -> InternalOpcode.CleanShared,
    CompactChiOpcode.Req.CleanInvalid -> InternalOpcode.CleanInvalid,
    CompactChiOpcode.Req.MakeInvalid -> InternalOpcode.MakeInvalid,
    CompactChiOpcode.Req.StashShared -> InternalOpcode.StashShared,
    CompactChiOpcode.Req.StashUnique -> InternalOpcode.StashUnique
  ))
  reqTask.size := io.req.bits.size
  reqTask.srcID := io.req.bits.srcID
  reqTask.tgtID := io.req.bits.tgtID
  reqTask.txnID := io.req.bits.txnID
  reqTask.expCompData := io.req.bits.expCompData
  reqTask.expCompStash := io.req.bits.expCompStash
  reqTask.alias := io.req.bits.tagAlias.orR
  reqTask.vaddr := io.vaddr
  reqTask.wayMask := Mux(io.req.bits.wayValid,
    UIntToOH(io.req.bits.way, p.ways), Fill(p.ways, 1.U(1.W)))
  reqTask.txTarget := MuxLookup(io.req.bits.opcode, 0.U(TxTarget.width.W))(Seq(
    CompactChiOpcode.Req.ReadOnce -> (1 << TxTarget.CchiDat).U(TxTarget.width.W),
    CompactChiOpcode.Req.ReadShared -> (1 << TxTarget.CchiDat).U(TxTarget.width.W),
    CompactChiOpcode.Req.ReadUnique -> ((1 << TxTarget.CchiRsp) | (1 << TxTarget.CchiDat)).U(TxTarget.width.W),
    CompactChiOpcode.Req.MakeUnique -> (1 << TxTarget.CchiRsp).U(TxTarget.width.W),
    CompactChiOpcode.Req.CleanShared -> (1 << TxTarget.CchiRsp).U(TxTarget.width.W),
    CompactChiOpcode.Req.CleanInvalid -> (1 << TxTarget.CchiRsp).U(TxTarget.width.W),
    CompactChiOpcode.Req.MakeInvalid -> (1 << TxTarget.CchiRsp).U(TxTarget.width.W),
    CompactChiOpcode.Req.StashShared -> Mux(io.req.bits.expCompStash,
      (1 << TxTarget.CchiRsp).U(TxTarget.width.W), 0.U),
    CompactChiOpcode.Req.StashUnique -> Mux(io.req.bits.expCompStash,
      (1 << TxTarget.CchiRsp).U(TxTarget.width.W), 0.U)
  ))

  val pftTask = Wire(new TaskBundle(p))
  pftTask := 0.U.asTypeOf(new TaskBundle(p))
  pftTask.tag := io.prefetchTask.bits.address(c.addrBits - 1, p.lineOffsetBits + p.setBits)
  pftTask.set := io.prefetchTask.bits.address(p.lineOffsetBits + p.setBits - 1, p.lineOffsetBits)
  pftTask.off := io.prefetchTask.bits.address(5, 0)
  pftTask.channel := TaskChannel.Req
  pftTask.opcode := Mux(io.prefetchTask.bits.unique, InternalOpcode.StashUnique, InternalOpcode.StashShared)
  pftTask.size := 6.U
  pftTask.fromL2pft := true.B
  pftTask.wayMask := Fill(p.ways, 1.U(1.W))

  val reqSupported = io.req.bits.opcode === CompactChiOpcode.Req.ReadOnce ||
    io.req.bits.opcode === CompactChiOpcode.Req.ReadShared ||
    io.req.bits.opcode === CompactChiOpcode.Req.ReadUnique ||
    io.req.bits.opcode === CompactChiOpcode.Req.MakeUnique ||
    io.req.bits.opcode === CompactChiOpcode.Req.CleanShared ||
    io.req.bits.opcode === CompactChiOpcode.Req.CleanInvalid ||
    io.req.bits.opcode === CompactChiOpcode.Req.MakeInvalid ||
    io.req.bits.opcode === CompactChiOpcode.Req.StashShared ||
    io.req.bits.opcode === CompactChiOpcode.Req.StashUnique
  assert(!io.req.valid || reqSupported, "unsupported Compact CHI RXREQ opcode")
  assert(!io.req.valid || !io.req.bits.excl, "exclusive Compact CHI RXREQ is unsupported")

  io.task.valid := io.req.valid || io.prefetchTask.valid
  io.task.bits := Mux(io.req.valid, reqTask, pftTask)
  io.req.ready := io.task.ready
  io.prefetchTask.ready := io.task.ready && !io.req.valid
}

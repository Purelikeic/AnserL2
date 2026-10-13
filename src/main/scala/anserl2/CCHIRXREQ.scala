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
    val held = Output(Bool())
  })

  val reqTask = Wire(new TaskBundle(p))
  reqTask := 0.U.asTypeOf(new TaskBundle(p))
  reqTask.tag := CacheAddress.tag(io.req.bits.addr, p)
  reqTask.set := CacheAddress.set(io.req.bits.addr, p)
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
  reqTask.upstreamTraceTag := io.req.bits.traceTag
  reqTask.traceTag := io.req.bits.traceTag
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
  pftTask.tag := CacheAddress.tag(io.prefetchTask.bits.address, p)
  pftTask.set := CacheAddress.set(io.prefetchTask.bits.address, p)
  pftTask.off := io.prefetchTask.bits.address(5, 0)
  pftTask.channel := TaskChannel.Req
  pftTask.opcode := Mux(io.prefetchTask.bits.unique, InternalOpcode.StashUnique, InternalOpcode.StashShared)
  pftTask.size := 6.U
  pftTask.fromL2pft := true.B
  pftTask.prefetchSource := io.prefetchTask.bits.source
  pftTask.prefetchAddress := io.prefetchTask.bits.address
  pftTask.traceTag := io.prefetchTask.bits.traceTag
  pftTask.upstreamTraceTag := io.prefetchTask.bits.traceTag
  pftTask.prefetchTraceTag := io.prefetchTask.bits.traceTag
  pftTask.pftResp := true.B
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
  if (c.txnIdBits > c.dbidBits) {
    assert(!io.req.valid || io.req.bits.txnID < (BigInt(1) << c.dbidBits).U,
      "REQ TxnID cannot be represented by the upstream response TxnID/DBID width")
  }
  assert(!io.req.valid || reqSupported, "unsupported Compact CHI RXREQ opcode")
  assert(!io.req.valid || !io.req.bits.excl, "exclusive Compact CHI RXREQ is unsupported")

  val ingress = Module(new StableArbiter(new TaskBundle(p), 2))
  ingress.io.in(0).valid := io.req.valid
  ingress.io.in(0).bits := reqTask
  ingress.io.in(1).valid := io.prefetchTask.valid
  ingress.io.in(1).bits := pftTask
  io.task <> ingress.io.out
  io.held := ingress.io.held
  io.req.ready := ingress.io.in(0).ready
  io.prefetchTask.ready := ingress.io.in(1).ready
}

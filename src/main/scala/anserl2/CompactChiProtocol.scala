package anserl2

import anserl2.compactchi._
import chisel3._
import chisel3.util._

/** Compact CHI request semantics shared by ingress and cache control. */
object CompactChiRequest {
  def supportedByAnserL2(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Req.StashShared, CompactChiOpcode.Req.StashUnique,
    CompactChiOpcode.Req.ReadNoSnp, CompactChiOpcode.Req.ReadOnce,
    CompactChiOpcode.Req.ReadShared, CompactChiOpcode.Req.WriteNoSnpPtl,
    CompactChiOpcode.Req.WriteNoSnpFull, CompactChiOpcode.Req.CleanShared,
    CompactChiOpcode.Req.CleanInvalid, CompactChiOpcode.Req.MakeInvalid,
    CompactChiOpcode.Req.ReadUnique, CompactChiOpcode.Req.MakeUnique)


  private def oneOf(opcode: UInt, values: UInt*): Bool =
    values.map(opcode === _).reduce(_ || _)

  def isSupported(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Req.ReadOnce,
    CompactChiOpcode.Req.ReadShared,
    CompactChiOpcode.Req.ReadUnique,
    CompactChiOpcode.Req.MakeUnique,
    CompactChiOpcode.Req.CleanShared,
    CompactChiOpcode.Req.CleanInvalid,
    CompactChiOpcode.Req.MakeInvalid,
    CompactChiOpcode.Req.StashShared,
    CompactChiOpcode.Req.StashUnique)

  def internalOpcode(opcode: UInt): UInt = MuxLookup(opcode, 0.U(4.W))(Seq(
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

  def initialTxTarget(opcode: UInt, expCompStash: Bool): UInt =
    MuxLookup(opcode, 0.U(TxTarget.width.W))(Seq(
      CompactChiOpcode.Req.ReadOnce -> (1 << TxTarget.CchiDat).U(TxTarget.width.W),
      CompactChiOpcode.Req.ReadShared -> (1 << TxTarget.CchiDat).U(TxTarget.width.W),
      CompactChiOpcode.Req.ReadUnique ->
        ((1 << TxTarget.CchiRsp) | (1 << TxTarget.CchiDat)).U(TxTarget.width.W),
      CompactChiOpcode.Req.MakeUnique -> (1 << TxTarget.CchiRsp).U(TxTarget.width.W),
      CompactChiOpcode.Req.CleanShared -> (1 << TxTarget.CchiRsp).U(TxTarget.width.W),
      CompactChiOpcode.Req.CleanInvalid -> (1 << TxTarget.CchiRsp).U(TxTarget.width.W),
      CompactChiOpcode.Req.MakeInvalid -> (1 << TxTarget.CchiRsp).U(TxTarget.width.W),
      CompactChiOpcode.Req.StashShared ->
        Mux(expCompStash, (1 << TxTarget.CchiRsp).U(TxTarget.width.W), 0.U),
      CompactChiOpcode.Req.StashUnique ->
        Mux(expCompStash, (1 << TxTarget.CchiRsp).U(TxTarget.width.W), 0.U)
    ))
}

/** AMBA CHI Issue E.b request semantics below the Compact CHI boundary. */
object DownstreamChiRequest {
  def isVictim(opcode: UInt): Bool = opcode === DownstreamOpcode.Evict ||
    opcode === DownstreamOpcode.WriteBackFull ||
    opcode === DownstreamOpcode.WriteCleanFull ||
    opcode === DownstreamOpcode.WriteEvictOrEvict

  def needsCompAck(opcode: UInt): Bool = opcode === DownstreamOpcode.ReadNotSharedDirty ||
    opcode === DownstreamOpcode.ReadUnique ||
    opcode === DownstreamOpcode.MakeUnique ||
    opcode === DownstreamOpcode.WriteEvictOrEvict
}

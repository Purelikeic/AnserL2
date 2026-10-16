package anserl2.compactchi

import anserl2._
import chisel3._

/** Protocol-level legality and response mapping for a Compact CHI endpoint. */
object CompactChiEdge {
  private def oneOf(value: UInt, values: UInt*): Bool =
    values.map(value === _).reduce(_ || _)

  def legalReq(opcode: UInt): Bool = CompactChiRequest.isSupported(opcode)

  def legalEvt(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Evt.Evict,
    CompactChiOpcode.Evt.WriteBackFull)

  def legalUpRsp(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Rsp.CompAck,
    CompactChiOpcode.Rsp.SnpResp)

  def legalUpDat(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Dat.NonCopyBackWrData,
    CompactChiOpcode.Dat.CopyBackWrData,
    CompactChiOpcode.Dat.SnpRespData)

  def legalDownRsp(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Rsp.CompStash,
    CompactChiOpcode.Rsp.Comp,
    CompactChiOpcode.Rsp.DBIDResp,
    CompactChiOpcode.Rsp.CompDBIDResp,
    CompactChiOpcode.Rsp.CompCMO)

  def legalDownDat(opcode: UInt): Bool = opcode === CompactChiOpcode.Dat.CompData

  def legalSnp(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Snp.SnpMakeInvalid,
    CompactChiOpcode.Snp.SnpToInvalid,
    CompactChiOpcode.Snp.SnpToShared,
    CompactChiOpcode.Snp.SnpToClean)

  def responseNeedsAck(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Req.ReadShared,
    CompactChiOpcode.Req.ReadUnique,
    CompactChiOpcode.Req.MakeUnique)

  def responseCarriesData(opcode: UInt): Bool = oneOf(opcode,
    CompactChiOpcode.Req.ReadNoSnp,
    CompactChiOpcode.Req.ReadOnce,
    CompactChiOpcode.Req.ReadShared,
    CompactChiOpcode.Req.ReadUnique)
}

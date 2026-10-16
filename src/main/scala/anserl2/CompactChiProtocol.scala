package anserl2

import chisel3._

/** Compatibility facade for the Compact CHI semantics package. */
object CompactChiRequest {
  def isSupported(opcode: UInt): Bool = compactchi.CompactChiRequest.isSupported(opcode)
  def internalOpcode(opcode: UInt): UInt = compactchi.CompactChiRequest.internalOpcode(opcode)
  def initialTxTarget(opcode: UInt, expCompStash: Bool): UInt =
    compactchi.CompactChiRequest.initialTxTarget(opcode, expCompStash)
}

/** Compatibility facade for downstream AMBA CHI request semantics. */
object DownstreamChiRequest {
  def isVictim(opcode: UInt): Bool = compactchi.DownstreamChiRequest.isVictim(opcode)
  def needsCompAck(opcode: UInt): Bool = compactchi.DownstreamChiRequest.needsCompAck(opcode)
}

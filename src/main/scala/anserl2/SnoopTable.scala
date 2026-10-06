package anserl2

import chisel3._
import chisel3.util._

/**
  * Snoopee response table for downstream CHI E.b Snoops, adapted from the
  * CoupledL2 snoop rules to the AnserL2 I/SC/UC/UD state space. The Resp
  * field encoding follows CoupledL2's CHICohStates: the resulting snoopee
  * state with the PassDirty bit (0b100) set for dirty responses, so
  * I=000, SC(SnpPass)=001, UC(PassDWT)=010 and dirty=110.
  *
  * Data rules (CPL2 doRespData):
  * - a dirty line returns data for every snoop except SnpMakeInvalid*,
  *   SnpStash*, SnpOnceFwd and SnpUniqueFwd (their data is discarded or
  *   stays local);
  * - RetToSrc returns data for the forwarded snoops whose outcome is a
  *   shared copy (SnpSharedFwd, SnpCleanFwd, SnpNotSharedDirtyFwd) on any
  *   valid line, and for the non-forwarded snoops only while the line is
  *   shared (SC);
  * - SnpOnce returns its unique clean copy (UC) and SnpOnceFwd returns a
  *   dirty copy (writeback nesting);
  * - SnpQuery, SnpStash* and SnpMakeInvalid* never return data.
  */
object DownstreamSnoopTable {
  val RespI = 0.U(3.W)
  val RespSC = 1.U(3.W)
  val RespUC = 2.U(3.W)
  val RespDirty = 6.U(3.W)
  val FwdStateNone = 0.U(3.W)
  val FwdStateSC = 1.U(3.W)
  val FwdStateUC = 2.U(3.W)

  private def isOneOf(opcode: UInt, ops: Seq[UInt]): Bool = ops.map(opcode === _).reduce(_ || _)

  def isFwded(opcode: UInt): Bool = isOneOf(opcode, Seq(
    DownstreamSnoopOpcode.SnpSharedFwd,
    DownstreamSnoopOpcode.SnpCleanFwd,
    DownstreamSnoopOpcode.SnpOnceFwd,
    DownstreamSnoopOpcode.SnpNotSharedDirtyFwd,
    DownstreamSnoopOpcode.SnpPreferUniqueFwd,
    DownstreamSnoopOpcode.SnpUniqueFwd))

  /** CHI Resp field for the snoopee's resulting state. */
  def respEncoding(state: CacheState.Type): UInt =
    Mux(state === CacheState.UD, RespDirty,
      Mux(state === CacheState.UC, RespUC,
        Mux(state === CacheState.SC, RespSC, RespI)))

  /** Snoops that remove the local copy outright. SnpOnce additionally drops
    * a unique clean copy (the data is passed on), while a dirty SnpOnce
    * cleans the line to SC instead. */
  def invalidates(opcode: UInt, state: CacheState.Type): Bool =
    isOneOf(opcode, Seq(
      DownstreamSnoopOpcode.SnpUnique,
      DownstreamSnoopOpcode.SnpUniqueFwd,
      DownstreamSnoopOpcode.SnpPreferUnique,
      DownstreamSnoopOpcode.SnpCleanInvalid,
      DownstreamSnoopOpcode.SnpMakeInvalid,
      DownstreamSnoopOpcode.SnpMakeInvalidStash)) ||
      (isOneOf(opcode, Seq(
        DownstreamSnoopOpcode.SnpOnce,
        DownstreamSnoopOpcode.SnpOnceFwd)) && state === CacheState.UC)

  private def dirtyReturnsData(opcode: UInt): Bool = isOneOf(opcode, Seq(
    DownstreamSnoopOpcode.SnpOnce,
    DownstreamSnoopOpcode.SnpShared,
    DownstreamSnoopOpcode.SnpClean,
    DownstreamSnoopOpcode.SnpNotSharedDirty,
    DownstreamSnoopOpcode.SnpSharedFwd,
    DownstreamSnoopOpcode.SnpCleanFwd,
    DownstreamSnoopOpcode.SnpNotSharedDirtyFwd,
    DownstreamSnoopOpcode.SnpPreferUnique,
    DownstreamSnoopOpcode.SnpPreferUniqueFwd,
    DownstreamSnoopOpcode.SnpUnique,
    DownstreamSnoopOpcode.SnpUniqueStash,
    DownstreamSnoopOpcode.SnpCleanShared,
    DownstreamSnoopOpcode.SnpCleanInvalid))

  private def retToSrcReturnsData(opcode: UInt, state: CacheState.Type): Bool =
    (isOneOf(opcode, Seq(
      DownstreamSnoopOpcode.SnpSharedFwd,
      DownstreamSnoopOpcode.SnpCleanFwd,
      DownstreamSnoopOpcode.SnpNotSharedDirtyFwd)) ||
      state === CacheState.SC && isOneOf(opcode, Seq(
        DownstreamSnoopOpcode.SnpShared,
        DownstreamSnoopOpcode.SnpClean,
        DownstreamSnoopOpcode.SnpCleanShared,
        DownstreamSnoopOpcode.SnpOnce,
        DownstreamSnoopOpcode.SnpUnique,
        DownstreamSnoopOpcode.SnpPreferUnique)))

  private def onceReturnsData(opcode: UInt, state: CacheState.Type): Bool =
    isOneOf(opcode, Seq(DownstreamSnoopOpcode.SnpOnce,
      DownstreamSnoopOpcode.SnpOnceFwd)) &&
      Mux(opcode === DownstreamSnoopOpcode.SnpOnceFwd,
        state === CacheState.UD, state === CacheState.UC)

  /** Whether the snoopee returns the line data to the Home. */
  def dataReturned(opcode: UInt, hit: Bool, state: CacheState.Type, retToSrc: Bool): Bool =
    hit && (dirtyReturnsData(opcode) && state === CacheState.UD ||
      retToSrcReturnsData(opcode, state) && retToSrc ||
      onceReturnsData(opcode, state))

  /** FwdState carried towards the forwarded requester: the state the DCT
    * target obtains. Zero for non-forwarded snoops. */
  def fwdState(opcode: UInt): UInt = MuxLookup(opcode, FwdStateNone)(Seq(
    DownstreamSnoopOpcode.SnpSharedFwd -> FwdStateSC,
    DownstreamSnoopOpcode.SnpCleanFwd -> FwdStateSC,
    DownstreamSnoopOpcode.SnpOnceFwd -> FwdStateUC,
    DownstreamSnoopOpcode.SnpUniqueFwd -> FwdStateUC,
    DownstreamSnoopOpcode.SnpNotSharedDirtyFwd -> FwdStateUC,
    DownstreamSnoopOpcode.SnpPreferUniqueFwd -> FwdStateUC))

  /** Opcodes that forward the snoop to the requester when the line is held. */
  def dctRequired(opcode: UInt, hit: Bool): Bool = isFwded(opcode) && hit

  /** RetToSrc is not a legal request for these snoops (CPL2 asserts). */
  def retToSrcIllegal(opcode: UInt): Bool = isOneOf(opcode, Seq(
    DownstreamSnoopOpcode.SnpUniqueStash,
    DownstreamSnoopOpcode.SnpQuery))
}

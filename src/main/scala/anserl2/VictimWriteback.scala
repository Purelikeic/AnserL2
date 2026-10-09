package anserl2

import chisel3._

/** Classification of an already scheduled E.b victim release, not an upstream
  * cacheable write transaction. The MSHR still decides whether a release is needed.
  *
  * Sources: CPL2 tl2chi/MSHR.scala isWriteCleanFull/isWriteBackFull/
  * isWriteEvictOrEvict and mp_release; Compact guide 8.3/8.4/8.6 and 10.3/10.4/10.6
  * give upstream Evict, dirty full-line writeback and CMO semantics. WriteCleanFull
  * and WriteEvictOrEvict here belong to the unchanged downstream E.b interface.
  * Use the reserved metadata, never a subsequent Directory hit or the incoming
  * request's address. MakeInvalid's discard/no-dirty-writeback gating stays in MSHR. */
object VictimWriteback {
  def opcode(state: CacheState.Type, request: UInt): UInt = {
    val dirty = state === CacheState.UD
    Mux(dirty,
      Mux(request === InternalOpcode.CleanShared,
        DownstreamOpcode.WriteCleanFull, DownstreamOpcode.WriteBackFull),
      Mux(InternalOpcode.isCmo(request), DownstreamOpcode.Evict,
        DownstreamOpcode.WriteEvictOrEvict))
  }
}

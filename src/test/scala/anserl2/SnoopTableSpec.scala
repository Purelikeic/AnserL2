package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/** Table-driven coverage of every supported downstream Snoop over the
  * I/SC/UC/UD directory states (Task 5 acceptance). */
class SnoopTableSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val opcodes = Seq(
    DownstreamSnoopOpcode.SnpShared, DownstreamSnoopOpcode.SnpOnce,
    DownstreamSnoopOpcode.SnpClean, DownstreamSnoopOpcode.SnpNotSharedDirty,
    DownstreamSnoopOpcode.SnpUnique, DownstreamSnoopOpcode.SnpPreferUnique,
    DownstreamSnoopOpcode.SnpUniqueStash, DownstreamSnoopOpcode.SnpStashShared,
    DownstreamSnoopOpcode.SnpStashUnique, DownstreamSnoopOpcode.SnpCleanShared,
    DownstreamSnoopOpcode.SnpCleanInvalid, DownstreamSnoopOpcode.SnpMakeInvalid,
    DownstreamSnoopOpcode.SnpMakeInvalidStash, DownstreamSnoopOpcode.SnpQuery,
    DownstreamSnoopOpcode.SnpSharedFwd, DownstreamSnoopOpcode.SnpCleanFwd,
    DownstreamSnoopOpcode.SnpOnceFwd, DownstreamSnoopOpcode.SnpNotSharedDirtyFwd,
    DownstreamSnoopOpcode.SnpPreferUniqueFwd, DownstreamSnoopOpcode.SnpUniqueFwd)

  private val states = Seq(CacheState.I, CacheState.SC, CacheState.UC, CacheState.UD)

  private def expectedResp(state: CacheState.Type): Int = state match {
    case CacheState.I  => 0
    case CacheState.SC => 1
    case CacheState.UC => 2
    case CacheState.UD => 6
  }

  it should "cover every supported snoop opcode and state pair" in {
    test(new SnoopTableProbe) { dut =>
      for (opcode <- opcodes) {
        for (state <- states) {
          for (retToSrc <- Seq(false, true)) {
            dut.io.opcode.poke(opcode)
            dut.io.state.poke(state)
            dut.io.retToSrc.poke(retToSrc.B)
            dut.io.hit.poke(true.B)
            dut.io.resp.expect(expectedResp(state).U)
            val dirty = state == CacheState.UD
            val shared = state == CacheState.SC
            val uniqueClean = state == CacheState.UC
            val makeInvalid = opcode == DownstreamSnoopOpcode.SnpMakeInvalid ||
              opcode == DownstreamSnoopOpcode.SnpMakeInvalidStash
            val stash = opcode == DownstreamSnoopOpcode.SnpStashShared ||
              opcode == DownstreamSnoopOpcode.SnpStashUnique
            val query = opcode == DownstreamSnoopOpcode.SnpQuery
            val fwdSharedOutcome = opcode == DownstreamSnoopOpcode.SnpSharedFwd ||
              opcode == DownstreamSnoopOpcode.SnpCleanFwd ||
              opcode == DownstreamSnoopOpcode.SnpNotSharedDirtyFwd
            val nonFwdShared = opcode == DownstreamSnoopOpcode.SnpShared ||
              opcode == DownstreamSnoopOpcode.SnpClean ||
              opcode == DownstreamSnoopOpcode.SnpCleanShared ||
              opcode == DownstreamSnoopOpcode.SnpOnce ||
              opcode == DownstreamSnoopOpcode.SnpUnique ||
              opcode == DownstreamSnoopOpcode.SnpPreferUnique
            val dataExpected = (dirty && !makeInvalid && !stash && !query &&
              opcode != DownstreamSnoopOpcode.SnpUniqueFwd) ||
              (retToSrc && fwdSharedOutcome) ||
              (retToSrc && shared && nonFwdShared) ||
              (uniqueClean && opcode == DownstreamSnoopOpcode.SnpOnce)
            dut.io.dataReturned.expect(dataExpected.B)
            val fwdExpected = opcode match {
              case DownstreamSnoopOpcode.SnpSharedFwd | DownstreamSnoopOpcode.SnpCleanFwd => 1
              case DownstreamSnoopOpcode.SnpOnceFwd | DownstreamSnoopOpcode.SnpUniqueFwd |
                   DownstreamSnoopOpcode.SnpNotSharedDirtyFwd |
                   DownstreamSnoopOpcode.SnpPreferUniqueFwd => 2
              case _ => 0
            }
            dut.io.fwdState.expect(fwdExpected.U)
            val invalidateExpected = makeInvalid ||
              opcode == DownstreamSnoopOpcode.SnpUnique ||
              opcode == DownstreamSnoopOpcode.SnpUniqueFwd ||
              opcode == DownstreamSnoopOpcode.SnpPreferUnique ||
              opcode == DownstreamSnoopOpcode.SnpCleanInvalid ||
              (uniqueClean && (opcode == DownstreamSnoopOpcode.SnpOnce ||
                opcode == DownstreamSnoopOpcode.SnpOnceFwd))
            dut.io.invalidates.expect(invalidateExpected.B)
            dut.io.retToSrcIllegal.expect(
              (opcode == DownstreamSnoopOpcode.SnpUniqueStash ||
                opcode == DownstreamSnoopOpcode.SnpQuery) && retToSrc)
          }
        }
      }
    }
  }
}

/** Minimal wrapper exposing the DownstreamSnoopTable for testing. */
class SnoopTableProbe extends Module {
  val io = IO(new Bundle {
    val opcode = Input(UInt(5.W))
    val state = Input(CacheState())
    val retToSrc = Input(Bool())
    val hit = Input(Bool())
    val resp = Output(UInt(3.W))
    val dataReturned = Output(Bool())
    val fwdState = Output(UInt(3.W))
    val invalidates = Output(Bool())
    val retToSrcIllegal = Output(Bool())
  })
  io.resp := DownstreamSnoopTable.respEncoding(io.state)
  io.dataReturned := DownstreamSnoopTable.dataReturned(io.opcode, io.hit, io.state, io.retToSrc)
  io.fwdState := DownstreamSnoopTable.fwdState(io.opcode)
  io.invalidates := DownstreamSnoopTable.invalidates(io.opcode, io.state)
  io.retToSrcIllegal := DownstreamSnoopTable.retToSrcIllegal(io.opcode) && io.retToSrc
}

package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class VictimPolicyProbe extends Module {
  private val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
  val io = IO(new Bundle {
    val state = Input(CacheState())
    val request = Input(UInt(4.W))
    val opcode = Output(UInt(7.W))
    val cmoNeedsVictim = Output(Bool())
    val cmoCopyback = Output(Bool())
  })
  io.opcode := VictimWriteback.opcode(io.state, io.request)
  val task = WireDefault(0.U.asTypeOf(new TaskBundle(p)))
  val dir = WireDefault(0.U.asTypeOf(new DirResult(p)))
  task.channel := TaskChannel.Req
  task.opcode := io.request
  dir.hit := io.state =/= CacheState.I
  dir.meta.state := io.state
  val progress = MSHRState.allocState(task, dir, p)
  io.cmoNeedsVictim := !progress.s_victimreq
  io.cmoCopyback := !progress.s_cbwrdata
}

class ReplacementSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "classify reserved clean dirty and CMO victims using CPL2 E.b opcodes" in {
    test(new VictimPolicyProbe) { dut =>
      // Explicit reference rows: invalid/MakeInvalid and clean CleanShared never
      // schedule a CMO release. Ordinary replacement scheduling is tested in MSHRCtl.
      val rows = Seq(
        (CacheState.SC, InternalOpcode.ReadShared, DownstreamOpcode.WriteEvictOrEvict, false, false),
        (CacheState.UC, InternalOpcode.ReadUnique, DownstreamOpcode.WriteEvictOrEvict, false, false),
        (CacheState.UD, InternalOpcode.ReadShared, DownstreamOpcode.WriteBackFull, false, false),
        (CacheState.UD, InternalOpcode.CleanShared, DownstreamOpcode.WriteCleanFull, true, true),
        (CacheState.UD, InternalOpcode.CleanInvalid, DownstreamOpcode.WriteBackFull, true, true),
        (CacheState.SC, InternalOpcode.CleanInvalid, DownstreamOpcode.Evict, true, false),
        (CacheState.UC, InternalOpcode.CleanInvalid, DownstreamOpcode.Evict, true, false),
        (CacheState.SC, InternalOpcode.CleanShared, DownstreamOpcode.Evict, false, false),
        (CacheState.UC, InternalOpcode.CleanShared, DownstreamOpcode.Evict, false, false),
        (CacheState.I, InternalOpcode.CleanInvalid, DownstreamOpcode.Evict, false, false))
      for ((state, request, opcode, release, copyback) <- rows) {
        dut.io.state.poke(state)
        dut.io.request.poke(request)
        dut.io.opcode.expect(opcode)
        dut.io.cmoNeedsVictim.expect(release.B)
        dut.io.cmoCopyback.expect(copyback.B)
      }
      for (state <- Seq(CacheState.I, CacheState.SC, CacheState.UC, CacheState.UD)) {
        dut.io.state.poke(state)
        dut.io.request.poke(InternalOpcode.MakeInvalid)
        dut.io.cmoNeedsVictim.expect(false.B)
        dut.io.cmoCopyback.expect(false.B)
      }
    }
  }


}

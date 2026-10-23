package anserl2

import chisel3._
import anserl2.utils.DRRIP
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class ReplacementProbe extends Module {
  val io = IO(new Bundle {
    val state = Input(Vec(4, UInt(2.W)))
    val way = Input(UInt(2.W))
    val hit = Input(Bool())
    val invalid = Input(Bool())
    val bimodal = Input(Bool())
    val requestType = Input(UInt(4.W))
    val set = Input(UInt(7.W))
    val next = Output(Vec(4, UInt(2.W)))
    val srripLeader = Output(Bool())
    val brripLeader = Output(Bool())
  })
  io.next := DRRIP.next(io.state, io.way, io.hit, io.invalid, io.bimodal, io.requestType)
  val leaders = DRRIP.leaders(io.set, 7)
  io.srripLeader := leaders._1
  io.brripLeader := leaders._2
}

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

  it should "apply CPL2 demand prefetch release and aging transitions" in {
    test(new ReplacementProbe) { dut =>
      for (i <- 0 until 4) dut.io.state(i).poke(i.U)
      dut.io.way.poke(3.U)
      dut.io.hit.poke(false.B)
      dut.io.invalid.poke(false.B)
      dut.io.bimodal.poke(false.B)
      dut.io.requestType.poke(1.U) // demand refill inserts at zero
      Seq(0, 1, 2, 0).zipWithIndex.foreach { case (value, i) => dut.io.next(i).expect(value.U) }
      dut.io.requestType.poke(3.U) // prefetch refill inserts at one
      Seq(0, 1, 2, 1).zipWithIndex.foreach { case (value, i) => dut.io.next(i).expect(value.U) }
      dut.io.way.poke(1.U)
      dut.io.hit.poke(true.B)
      dut.io.requestType.poke(4.U) // first-use non-prefetch release
      dut.io.next(1).expect(2.U)
      dut.io.bimodal.poke(true.B)
      dut.io.next(1).expect(3.U)
      dut.io.requestType.poke(12.U) // reused non-prefetch release
      dut.io.next(1).expect(0.U)
      dut.io.requestType.poke(2.U) // prefetch hit leaves its RRPV unchanged
      dut.io.next(1).expect(1.U)
      dut.io.requestType.poke(1.U)
      dut.io.hit.poke(false.B)
      Seq(2, 0, 0, 1).zipWithIndex.foreach { case (value, i) => dut.io.next(i).expect(value.U) }
      dut.io.invalid.poke(true.B) // filling an invalid way must not age others
      Seq(0, 0, 2, 3).zipWithIndex.foreach { case (value, i) => dut.io.next(i).expect(value.U) }
    }
  }

  it should "use CPL2 complementary set-dueling leaders for the 128-set geometry" in {
    test(new ReplacementProbe) { dut =>
      for ((set, srrip, brrip) <- Seq((0, true, false), (127, true, false),
        (71, false, true), (56, false, true), (24, false, false))) {
        dut.io.set.poke(set.U)
        dut.io.srripLeader.expect(srrip.B)
        dut.io.brripLeader.expect(brrip.B)
      }
    }
  }
}

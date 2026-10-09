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

class ReplacementSpec extends AnyFlatSpec with ChiselScalatestTester {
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

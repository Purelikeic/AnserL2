package anserl2

import anserl2.utils.{RoundRobinArbiter, StableArbiter}
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class StableArbiterSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "retain a stalled selection when a higher-priority producer arrives" in {
    test(new StableArbiter(UInt(16.W), 2)) { dut =>
      dut.io.in(0).valid.poke(false.B)
      dut.io.in(1).valid.poke(true.B)
      dut.io.in(1).bits.poke("h1234".U)
      dut.io.out.ready.poke(false.B)
      dut.io.out.valid.expect(true.B)
      dut.clock.step()
      dut.io.in(0).valid.poke(true.B)
      dut.io.in(0).bits.poke("habcd".U)
      for (_ <- 0 until 8) {
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.expect("h1234".U)
        dut.io.in(0).ready.expect(false.B)
        dut.clock.step()
      }
      dut.io.out.ready.poke(true.B)
      dut.io.in(1).ready.expect(true.B)
      dut.clock.step()
      dut.io.in(1).valid.poke(false.B)
      dut.io.out.bits.expect("habcd".U)
      dut.io.in(0).ready.expect(true.B)
    }
  }

  it should "rotate a continuously valid set of producers after each handshake" in {
    test(new RoundRobinArbiter(UInt(8.W), 3)) { dut =>
      for (i <- 0 until 3) {
        dut.io.in(i).valid.poke(true.B)
        dut.io.in(i).bits.poke((10 + i).U)
      }
      dut.io.out.ready.poke(true.B)
      for (expected <- Seq(10, 11, 12, 10, 11, 12)) {
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.expect(expected.U)
        dut.clock.step()
      }
    }
  }
}

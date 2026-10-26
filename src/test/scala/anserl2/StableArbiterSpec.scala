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

  it should "hold a stalled round-robin flit and interleave multi-beat producers in order" in {
    // Models the top-level downstream TXDAT merge: each producer is a 2-beat serializer.
    test(new RoundRobinArbiter(UInt(8.W), 3)) { dut =>
      val beats = Array(Seq(0x10, 0x11), Seq(0x20, 0x21), Seq(0x30, 0x31))
      val sent = Array(0, 0, 0)
      def drive(): Unit = for (i <- 0 until 3) {
        dut.io.in(i).valid.poke((sent(i) < 2).B)
        dut.io.in(i).bits.poke(beats(i)(math.min(sent(i), 1)).U)
      }
      drive()
      // Stall: the first selection must not change while ready is low.
      dut.io.out.ready.poke(false.B)
      val first = dut.io.chosen.peek().litValue.toInt
      for (_ <- 0 until 3) {
        dut.io.out.valid.expect(true.B)
        dut.io.chosen.expect(first.U)
        dut.io.out.bits.expect(beats(first)(0).U)
        dut.clock.step()
      }
      dut.io.held.expect(true.B)
      dut.io.out.ready.poke(true.B)
      var order = Seq.empty[Int]
      while (sent.sum < 6) {
        val i = dut.io.chosen.peek().litValue.toInt
        dut.io.out.bits.expect(beats(i)(sent(i)).U)
        order :+= i
        sent(i) += 1
        dut.clock.step()
        drive()
      }
      // Beats from different producers interleave, and each producer stays in order.
      assert(order == Seq(0, 1, 2, 0, 1, 2), s"round-robin order $order")
      dut.io.out.valid.expect(false.B)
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

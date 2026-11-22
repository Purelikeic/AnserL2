package anserl2.prefetch

import anserl2.CacheParams
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class BOPTrainingFanoutSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "deliver training independently when one predictor fills its queue" in {
    test(new BOPTrainingFanout(CacheParams())) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.out(0).ready.poke(true.B)
      dut.io.out(1).ready.poke(false.B)
      dut.clock.step()
      for (sample <- 1 to 7) {
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.address.poke((sample * 64).U)
        dut.io.in.ready.expect(true.B)
        dut.io.dropped.expect((if (sample <= 4) 0 else 2).U)
        if (sample > 1) {
          dut.io.out(0).valid.expect(true.B)
          dut.io.out(0).bits.address.expect(((sample - 1) * 64).U)
          dut.io.out(1).valid.expect(true.B)
          dut.io.out(1).bits.address.expect(64.U)
        }
        dut.clock.step()
      }
      dut.io.in.valid.poke(false.B)
      dut.io.dropped.expect(0.U)
      dut.io.out(0).bits.address.expect((7 * 64).U)
      dut.io.queued.expect(5.U)
      dut.io.out(1).ready.poke(true.B)
      for (sample <- 1 to 4) {
        dut.io.out(1).valid.expect(true.B)
        dut.io.out(1).bits.address.expect((sample * 64).U)
        dut.clock.step()
      }
      dut.io.out.foreach(_.valid.expect(false.B))
      dut.io.queued.expect(0.U)
    }
  }
}

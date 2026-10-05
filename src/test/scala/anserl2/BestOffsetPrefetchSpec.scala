package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class BestOffsetPrefetchSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "learn a repeated line offset" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new BestOffsetPrefetch(p)) { dut =>
      dut.io.out.ready.poke(true.B)
      dut.io.train.valid.poke(true.B)
      dut.io.train.bits.poke(0.U)
      dut.clock.step()
      dut.io.train.bits.poke((2 * p.lineBytes).U)
      dut.clock.step()
      dut.io.train.bits.poke((4 * p.lineBytes).U)
      dut.clock.step()
      dut.io.train.valid.poke(false.B)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.address.expect((6 * p.lineBytes).U)
      dut.io.out.bits.unique.expect(false.B)
    }
  }
}

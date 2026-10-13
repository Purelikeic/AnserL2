package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class FlushCtlSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "drain a promised line through deassert and restart after reassert" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2)
    test(new FlushCtl(p)) { dut =>
      dut.io.flush.poke(true.B)
      dut.io.task.ready.poke(false.B)
      dut.io.lineDone.poke(false.B)
      dut.io.snpBlock.poke(false.B)
      dut.clock.step(2)
      dut.io.flush.poke(false.B)
      dut.clock.step(3)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.set.expect(0.U)
      dut.io.task.bits.cmoWay.expect(0.U)
      dut.io.task.ready.poke(true.B)
      dut.clock.step()
      dut.io.flush.poke(true.B)
      dut.clock.step(2)
      dut.io.task.valid.expect(false.B)
      dut.io.lineDone.poke(true.B)
      dut.clock.step()
      dut.io.lineDone.poke(false.B)
      dut.clock.step()
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.set.expect(0.U)
      dut.io.task.bits.cmoWay.expect(0.U)
      dut.io.done.expect(false.B)
    }
  }

  it should "scan every set and way exactly once" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new FlushCtl(p)) { dut =>
      dut.io.flush.poke(true.B)
      dut.io.task.ready.poke(true.B)
      dut.io.lineDone.poke(false.B)
      dut.io.snpBlock.poke(false.B)
      dut.clock.step()
      var seen = Seq.empty[(BigInt, BigInt)]
      for (_ <- 0 until 4) {
        dut.io.task.valid.expect(true.B)
        seen = seen :+ (
          dut.io.task.bits.set.peek().litValue,
          dut.io.task.bits.cmoWay.peek().litValue)
        dut.clock.step()
        dut.io.lineDone.poke(true.B)
        dut.clock.step()
        dut.io.lineDone.poke(false.B)
      }
      seen shouldBe Seq((0, 0), (0, 1), (1, 0), (1, 1))
      dut.io.done.expect(true.B)
    }
  }

  it should "hold the Flush task while a downstream Snoop is in flight" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new FlushCtl(p)) { dut =>
      dut.io.flush.poke(true.B)
      dut.io.task.ready.poke(true.B)
      dut.io.lineDone.poke(false.B)
      dut.io.snpBlock.poke(true.B)
      dut.clock.step()
      dut.clock.step()
      // the scan does not advance while the Snoop window is open
      dut.io.task.valid.expect(false.B)
      dut.io.done.expect(false.B)
      // releasing the window offers the task combinationally; the take
      // latches at the next edge
      dut.io.snpBlock.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.set.expect(0.U)
      dut.io.task.bits.cmoWay.expect(0.U)
      dut.clock.step()
      dut.io.task.valid.expect(false.B)
      dut.io.lineDone.poke(true.B)
      dut.clock.step()
      dut.io.lineDone.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.set.expect(0.U)
      dut.io.task.bits.cmoWay.expect(1.U)
    }
  }
}

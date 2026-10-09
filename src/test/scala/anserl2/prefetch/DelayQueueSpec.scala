package anserl2.prefetch

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable
import scala.util.Random

class DelayQueueSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "match independent deadline, overflow and stalled-head rules" in {
    val params = BOPParameters(dQEntries = 4, dQLatency = 3, dQMaxLatency = 16)
    val pending = mutable.Queue.empty[(Int, Int)]
    val rnd = new Random(7)
    var drops = 0
    test(new DelayQueue(24, params)) { dut =>
      for (cycle <- 0 until 160) {
        val control = if (cycle % 3 == 0) 0 else 2
        val latency = if (control == 0) 3 else control
        val offer = cycle < 100
        val ready = cycle >= 14 && rnd.nextInt(3) != 0
        val valid = pending.headOption.exists(_._2 <= cycle)
        val full = pending.size == 4
        dut.io.delayCycles.poke(control.U)
        dut.io.in.valid.poke(offer.B)
        dut.io.in.bits.poke((cycle + 32).U)
        dut.io.out.ready.poke(ready.B)
        dut.io.in.ready.expect(true.B)
        dut.io.dropped.expect((offer && full).B)
        dut.io.out.valid.expect(valid.B)
        if (valid) dut.io.out.bits.expect((pending.front._1 * 64).U)
        if (offer && full) drops += 1
        if (valid && ready) pending.dequeue()
        if (offer && !full) pending.enqueue((cycle + 32, cycle + latency + 1))
        dut.clock.step()
      }
      pending shouldBe empty
      drops should be > 0
      dut.io.out.valid.expect(false.B)
    }
  }
}

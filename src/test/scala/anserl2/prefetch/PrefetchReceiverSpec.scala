package anserl2.prefetch

import anserl2.CacheParams
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class PrefetchReceiverSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "adapt a physical L1D prefetch address into an L2 PrefetchReq" in {
    // CoupledL2 PrefetchReceiver contract: physical address, source preserved,
    // no virtual translation and no exclusive/unique request.
    test(new PrefetchReceiver(CacheParams())) { dut =>
      dut.io.enable.poke(true.B)
      dut.io.out.ready.poke(false.B)
      dut.io.in.valid.poke(true.B)
      dut.io.in.bits.addr.poke("h123456789abc".U)
      dut.io.in.bits.source.poke(PrefetchSource.L1D.U)
      dut.io.in.bits.traceTag.poke(true.B)
      dut.io.out.valid.expect(false.B)
      dut.io.dropped.valid.expect(false.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.address.expect("h123456789a80".U)
      dut.io.out.bits.unique.expect(false.B)
      dut.io.out.bits.source.expect(PrefetchSource.L1D.U)
      dut.io.out.bits.traceTag.expect(true.B)
      dut.io.enable.poke(false.B)
      dut.io.out.valid.expect(true.B)
      dut.io.out.ready.poke(true.B)
      dut.clock.step()
      dut.io.out.valid.expect(false.B)
    }
  }

  it should "capture a valid pulse and report bounded overflow" in {
    val p = CacheParams()
    test(new PrefetchReceiver(p, depth = 1)) { dut =>
      dut.io.enable.poke(true.B)
      dut.io.out.ready.poke(false.B)
      dut.io.in.bits.source.poke(PrefetchSource.L1D.U)
      dut.io.in.bits.traceTag.poke(false.B)
      dut.io.in.bits.addr.poke("h2000".U)
      dut.io.in.valid.poke(true.B)
      dut.clock.step()
      dut.io.in.bits.addr.poke("h3000".U)
      dut.io.in.valid.poke(true.B)
      dut.io.dropped.valid.expect(true.B)
      dut.io.dropped.bits.addr.expect("h3000".U)
      dut.io.droppedCount.expect(0.U)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.dropped.valid.expect(false.B)
      dut.io.droppedCount.expect(1.U)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.address.expect("h2000".U)
    }
  }

  it should "release one held L1D request when the downstream prefetch arbiter is ready" in {
    test(new PrefetchReceiver(CacheParams())) { dut =>
      dut.io.enable.poke(true.B)
      dut.io.out.ready.poke(false.B)
      dut.io.in.valid.poke(true.B)
      dut.io.in.bits.addr.poke("h2003".U)
      dut.io.in.bits.source.poke(PrefetchSource.L1D.U)
      dut.io.in.bits.traceTag.poke(false.B)
      dut.io.out.valid.expect(false.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(true.B)
      dut.io.out.valid.expect(true.B)
      dut.clock.step()
      dut.io.out.valid.expect(false.B)
    }
  }
}

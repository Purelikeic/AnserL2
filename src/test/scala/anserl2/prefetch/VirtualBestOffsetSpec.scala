package anserl2.prefetch

import anserl2.CacheParams
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class VirtualBestOffsetSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "train with virtual addresses and issue only validated physical predictions" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2)
    val profile = BOPParameters.vbop.copy(offsetList = Seq(1), rrTableEntries = 8,
      scoreBits = 1, badScore = 1, roundMax = 8, dQLatency = 1)
    test(new PBestOffsetPrefetch(p, profile)) { dut =>
      val tlb = dut.io.translation.get
      dut.io.train.valid.poke(false.B)
      dut.io.resp.valid.poke(false.B)
      dut.io.req.ready.poke(false.B)
      dut.io.enable.poke(true.B)
      dut.io.degree.poke(1.U)
      dut.io.delayCycles.poke(0.U)
      tlb.req.ready.poke(false.B)
      tlb.resp.valid.poke(false.B)
      dut.clock.step(2)

      def train(va: Int, pa: Int, valid: Boolean = true): Unit = {
        dut.io.train.bits.address.poke(pa.U)
        dut.io.train.bits.vaddr.poke(va.U)
        dut.io.train.bits.vaddrValid.poke(valid.B)
        dut.io.train.bits.demand.poke(true.B)
        dut.io.train.bits.hit.poke(false.B)
        dut.io.train.bits.unique.poke(true.B)
        dut.io.train.bits.source.poke(2.U)
        dut.io.train.valid.poke(true.B)
        dut.io.train.ready.expect(true.B)
        dut.clock.step()
        dut.io.train.valid.poke(false.B)
      }
      train(0x1000, 0xa000)
      dut.clock.step(4)
      train(0x1040, 0xa040)
      dut.clock.step(5)
      dut.io.disabled.expect(false.B)
      dut.io.offset.expect(1.S)
      train(0x1080, 0xa080, valid = false)
      dut.io.req.valid.expect(false.B)
      tlb.req.valid.expect(false.B)
      train(0x1080, 0xa080)
      dut.io.req.valid.expect(true.B)
      dut.io.req.bits.address.expect(0xa0c0.U)
      dut.io.req.bits.vaddr.expect(0x10c0.U)
      dut.io.req.bits.prefetchSource.expect(PrefetchSource.VBOP.U)
      dut.io.req.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.ready.poke(false.B)
      dut.clock.step(4)

      for (allow <- Seq(false, true)) {
        train(0x1fc0, 0xafc0)
        for (_ <- 0 until 3) {
          tlb.req.valid.expect(true.B)
          tlb.req.bits.expect(0x2000.U)
          dut.io.req.valid.expect(false.B)
          dut.clock.step()
        }
        tlb.req.ready.poke(true.B)
        dut.clock.step()
        tlb.req.ready.poke(false.B)
        tlb.req.valid.expect(false.B)
        dut.io.req.valid.expect(false.B)
        tlb.resp.ready.expect(true.B)
        tlb.resp.bits.paddr.poke(0xf000.U)
        tlb.resp.bits.cacheable.poke(allow.B)
        tlb.resp.valid.poke(true.B)
        dut.clock.step()
        tlb.resp.valid.poke(false.B)
        dut.io.req.valid.expect(allow.B)
        if (allow) {
          for (_ <- 0 until 3) {
            dut.io.req.bits.address.expect(0xf000.U)
            dut.io.req.bits.vaddr.expect(0x2000.U)
            dut.io.req.bits.unique.expect(true.B)
            dut.io.req.bits.source.expect(2.U)
            dut.clock.step()
          }
          dut.io.req.ready.poke(true.B)
          dut.clock.step()
        }
        dut.clock.step(5)
        dut.io.req.valid.expect(false.B)
      }
    }
  }
}

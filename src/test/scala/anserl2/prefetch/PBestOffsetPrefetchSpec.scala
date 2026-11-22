package anserl2.prefetch

import anserl2.CacheParams
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable

class PBestOffsetPrefetchSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private case class Sample(address: BigInt, source: Int, unique: Boolean,
    demand: Boolean, hit: Boolean, prefetched: Boolean, tag: Boolean) {
    def eligible: Boolean = demand && (!hit || prefetched)
  }
  private case class Expected(address: BigInt, source: Int, unique: Boolean, tag: Boolean)

  for ((direction, gate) <- Seq((-1, false), (1, false), (1, true))) {
  it should s"match independent physical teacher decisions ($direction, gate=$gate)" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, addrBits = 24)
    val cfg = BOPParameters(virtualTrain = false, rrTableEntries = 16, rrTagBits = 8,
      scoreBits = 3, roundMax = 8, badScore = 2, dQEntries = 8, dQLatency = 2,
      dQMaxLatency = 16, offsetList = Seq(-2, 2), issueConfidenceGate = gate,
      issueConfidenceThreshold = 2)
    val reference = new BOPReference(p.addrBits, cfg)
    val expected = mutable.Queue.empty[Expected]
    var sample: Option[Sample] = None
    var offered = 0
    var generated = 0
    var sent = 0
    var crossPageSuppressed = 0
    var learnedDirection = false
    var confidenceSuppressed = false
    var confidenceRecovered = false
    test(new PBestOffsetPrefetch(p, cfg)) { dut =>
      val trainUntil = if (gate) 1200 else 480
      for (cycle <- 0 until trainUntil + 170) {
        if (sample.isEmpty && cycle < trainUntil && cycle % 4 == 0) {
          val index = offered
          val addr = if (gate && cycle < 280) 0x6000 + index * 512 else 0x20000 + direction * index * 128
          sample = Some(Sample(BigInt(addr), index % 4, index % 2 == 0,
            index % 17 != 8, index % 11 == 6 || index % 5 == 3, index % 5 == 3, index % 3 == 0))
          offered += 1
        }
        val enable = !(cycle >= 268 && cycle < 290)
        val degree = if (cycle >= 345 && cycle < 365) 0 else 1
        val ready = !(cycle >= 260 && cycle < 287) && cycle % 9 != 2
        dut.io.enable.poke(enable.B)
        dut.io.degree.poke(degree.U)
        dut.io.delayCycles.poke(0.U)
        dut.io.req.ready.poke(ready.B)
        dut.io.train.valid.poke(sample.nonEmpty.B)
        sample.foreach { value =>
          dut.io.train.bits.address.poke(value.address.U)
          dut.io.train.bits.vaddr.poke((value.address + 0x400000).U)
          dut.io.train.bits.unique.poke(value.unique.B)
          dut.io.train.bits.source.poke(value.source.U)
          dut.io.train.bits.demand.poke(value.demand.B)
          dut.io.train.bits.hit.poke(value.hit.B)
          dut.io.train.bits.prefetched.poke(value.prefetched.B)
          dut.io.train.bits.prefetchSource.poke(1.U)
          dut.io.train.bits.requestSource.poke(2.U)
          dut.io.train.bits.traceTag.poke(value.tag.B)
        }
        // Completion feedback must not invent score bonuses or insert a
        // response address into the RR table in the reference teacher path.
        dut.io.resp.valid.poke((cycle % 13 == 0).B)
        dut.io.resp.bits.address.poke(0x1f0000.U)
        dut.io.resp.bits.vaddr.poke(0.U)
        dut.io.resp.bits.prefetchSource.poke(PrefetchSource.PBOP.U)
        dut.io.resp.bits.denied.poke((cycle % 26 == 0).B)
        dut.io.resp.bits.traceTag.poke(false.B)
        dut.io.resp.ready.expect(true.B)
        dut.io.offset.expect(reference.offset.S)
        dut.io.disabled.expect(reference.disabled.B)
        learnedDirection ||= reference.offset * direction > 0 && !reference.disabled
        dut.io.req.valid.expect(expected.nonEmpty.B)
        expected.headOption.foreach { value =>
          dut.io.req.bits.address.expect(value.address.U)
          dut.io.req.bits.source.expect(value.source.U)
          dut.io.req.bits.unique.expect(value.unique.B)
          dut.io.req.bits.traceTag.expect(value.tag.B)
          dut.io.req.bits.prefetchSource.expect(PrefetchSource.PBOP.U)
          dut.io.req.bits.vaddr.expect(0.U)
          if (ready) { expected.dequeue(); sent += 1 }
        }
        val accepted = sample.nonEmpty && dut.io.train.ready.peek().litToBoolean
        var learningAddress: Option[BigInt] = None
        if (accepted) {
          val value = sample.get
          if (value.eligible) {
            reference.ready shouldBe true
            learningAddress = Some(value.address)
            val predicted = (value.address + reference.offset * 64) & ((BigInt(1) << p.addrBits) - 1)
            val samePage = (value.address >> 12) == (predicted >> 12)
            if (enable && degree != 0 && !reference.disabled) {
              if (!samePage) crossPageSuppressed += 1
              else if (!reference.confidenceAllowsIssue) confidenceSuppressed = true
              else {
                confidenceRecovered ||= confidenceSuppressed
                expected.enqueue(Expected(predicted, value.source, value.unique, value.tag))
                generated += 1
              }
            }
          }
          sample = None
        }
        reference.step(learningAddress)
        dut.clock.step()
      }
      sample shouldBe empty
      expected shouldBe empty
      generated shouldBe sent
      sent should be > 20
      crossPageSuppressed should be > 0
      learnedDirection shouldBe true
      if (gate) {
        confidenceSuppressed shouldBe true
        confidenceRecovered shouldBe true
      }
      reference.phases should be > 3
      dut.io.req.valid.expect(false.B)
    }
  }
  }

  it should "use the distinct CoupledL2 physical and virtual candidate defaults" in {
    val cfg = BOPParameters.pbop
    cfg.badScore shouldBe 1
    cfg.offsetList.size shouldBe 37
    cfg.virtualTrain shouldBe false
    cfg.offsetList shouldBe Seq(-32, -30, -27, -25, -24, -20, -18, -16, -15,
      -12, -10, -9, -8, -6, -5, -4, -3, -2, -1,
      1, 2, 3, 4, 5, 6, 8, 9, 10, 12, 15, 16, 18, 20, 24, 25, 27, 30)
    BOPParameters.vbop.badScore shouldBe 2
    BOPParameters.vbop.virtualTrain shouldBe true
    BOPParameters.vbop.offsetList.take(6) shouldBe Seq(-117, -147, -91, 117, 147, 91)
    BOPParameters.vbop.offsetList.drop(6) shouldBe BOPParameters.offsets
    test(new PBestOffsetPrefetch()) { dut =>
      dut.io.enable.poke(false.B)
      dut.io.degree.poke(0.U)
      dut.io.delayCycles.poke(0.U)
      dut.io.train.valid.poke(false.B)
      dut.io.resp.valid.poke(false.B)
      dut.io.req.ready.poke(false.B)
      dut.clock.step(3)
      dut.io.req.valid.expect(false.B)
      dut.io.offset.expect(2.S)
      dut.io.disabled.expect(true.B)
    }
  }
}

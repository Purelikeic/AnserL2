package anserl2.prefetch

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable

/** Host integer state machine is an independent CPL2 teacher-phase scoreboard.
  * Expected pointer/winner/disable values are never read from DUT state. */
class OffsetScoreTableSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "retain the first signed candidate when scores tie" in {
    val params = BOPParameters(scoreBits = 5, roundMax = 2, badScore = 1, offsetList = Seq(-2, 2))
    test(new OffsetScoreTable(24, params)) { dut =>
      dut.io.train.valid.poke(false.B)
      dut.io.result.valid.poke(false.B)
      dut.io.test.ready.poke(true.B)
      dut.clock.step() // initial idle publishes disabled score-zero phase
      for (cycle <- 1 to 6) {
        dut.io.train.valid.poke((cycle <= 4).B)
        dut.io.train.bits.poke((0x4000 + cycle * 64).U)
        dut.io.result.valid.poke((cycle >= 3).B)
        dut.io.result.bits.ptr.poke(((cycle - 3) & 1).U)
        dut.io.result.bits.hit.poke(true.B)
        dut.clock.step()
      }
      dut.io.train.valid.poke(false.B)
      dut.io.result.valid.poke(false.B)
      dut.io.prefetchOffset.expect((-2).S)
      dut.io.prefetchDisable.expect(false.B)
      dut.io.phaseOffset.expect((-2).S)
      dut.io.phaseScore.expect(2.U)
    }
  }

  it should "match independent signed winner, score/round and bad-score phase rules" in {
    val params = BOPParameters(scoreBits = 2, roundMax = 4, badScore = 2, offsetList = Seq(-2, 2))
    var learning = false
    val scores = Array(0, 0)
    var ptr = 0
    var round = 0
    var bestOffset = 2
    var bestScore = 0
    var issueOffset = 2
    var disabled = false
    var phasePulse = false
    var phaseOffset = 2
    var phaseScore = 0
    var phases = 0
    var requests = 0
    var sawNegative = false
    var sawPositive = false
    var sawDisabled = false
    val responses = mutable.Queue.empty[(Int, Int, Boolean)]
    test(new OffsetScoreTable(24, params)) { dut =>
      for (cycle <- 0 until 240) {
        val response = responses.headOption.filter(_._1 == cycle)
        val offer = cycle % 7 != 3
        dut.io.train.valid.poke(offer.B)
        dut.io.train.bits.poke((0x4000 + requests * 64).U)
        dut.io.test.ready.poke(true.B) // actual RR lookup is always ready
        dut.io.result.valid.poke(response.nonEmpty.B)
        response.foreach { case (_, index, hit) =>
          dut.io.result.bits.ptr.poke(index.U)
          dut.io.result.bits.hit.poke(hit.B)
        }
        dut.io.train.ready.expect(learning.B)
        dut.io.test.valid.expect((learning && offer).B)
        if (learning && offer) {
          dut.io.test.bits.address.expect((0x4000 + requests * 64).U)
          dut.io.test.bits.ptr.expect(ptr.U)
          dut.io.test.bits.offset.expect(params.offsetList(ptr).S)
        }
        dut.io.prefetchOffset.expect(issueOffset.S)
        dut.io.prefetchDisable.expect(disabled.B)
        dut.io.phaseEnd.expect(phasePulse.B)
        dut.io.phaseOffset.expect(phaseOffset.S)
        dut.io.phaseScore.expect(phaseScore.U)
        sawNegative ||= issueOffset < 0 && !disabled
        sawPositive ||= issueOffset > 0 && !disabled
        sawDisabled ||= phases > 2 && disabled
        val hit = response.exists(_._3)
        val resultPtr = response.map(_._2).getOrElse(0)
        val nextScore = math.min(params.scoreMax, scores(resultPtr) + 1)
        val renew = hit && nextScore > bestScore
        val newBestOffset = if (renew) params.offsetList(resultPtr) else bestOffset
        val newBestScore = if (renew) nextScore else bestScore
        val finished = learning && (round >= params.roundMax || hit && nextScore >= params.scoreMax)
        response.foreach(_ => responses.dequeue())
        if (learning && offer) {
          val hitForPhase = phases % 3 match {
            case 0 => ptr == 0
            case 1 => ptr == 1
            case _ => false
          }
          responses.enqueue((cycle + 2, ptr, hitForPhase))
          requests += 1
        }
        if (!learning) {
          java.util.Arrays.fill(scores, 0)
          ptr = 0
          round = 0
          issueOffset = bestOffset
          disabled = bestScore < params.badScore
          bestScore = 0
          learning = true
        } else {
          if (offer) {
            if (ptr == 1) { ptr = 0; round += 1 } else ptr += 1
          }
          if (hit) { scores(resultPtr) = nextScore; bestOffset = newBestOffset; bestScore = newBestScore }
          if (finished) { learning = false; phases += 1 }
        }
        phasePulse = finished
        if (finished) { phaseOffset = newBestOffset; phaseScore = newBestScore }
        dut.clock.step()
      }
      phases should be > 10
      sawNegative shouldBe true
      sawPositive shouldBe true
      sawDisabled shouldBe true
    }
  }
}

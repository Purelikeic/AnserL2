package anserl2.prefetch

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable
import scala.util.Random

/** Reference-rule model is host Scala integer state, independent of hardware
  * hashes and queue storage. It follows the cited CPL2 RR partial-tag mapping. */
class RecentRequestTableSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "match independent signed-offset partial-tag and collision vectors" in {
    val params = BOPParameters(rrTableEntries = 8, rrTagBits = 6, offsetList = Seq(-8, -2, 2, 8))
    val bits = 24
    val golden = mutable.Map.empty[Int, Int]
    def mapping(address: BigInt): (Int, Int) = {
      val line = address >> 6
      val index = ((line & 7) ^ ((line >> 3) & 7)).toInt
      val tag = ((line >> 3) & 63).toInt
      (index, tag)
    }
    test(new RecentRequestTable(bits, params)) { dut =>
      dut.io.write.valid.poke(false.B)
      dut.io.lookup.valid.poke(false.B)
      val rnd = new Random(42)
      val pending = mutable.Queue.empty[(Int, Int, Boolean)]
      for (cycle <- 0 until 160) {
        val expectation = pending.headOption.filter(_._1 == cycle)
        dut.io.result.valid.expect(expectation.nonEmpty.B)
        expectation.foreach { case (_, ptr, hit) =>
          dut.io.result.bits.ptr.expect(ptr.U)
          dut.io.result.bits.hit.expect(hit.B)
          pending.dequeue()
        }
        val writeAddress = BigInt((rnd.nextInt(16) + 32) * 64)
        val offset = params.offsetList(cycle % params.offsetList.size)
        val target = if (cycle % 3 == 0) writeAddress else BigInt((rnd.nextInt(16) + 32) * 64)
        val query = (target + offset * 64) & ((BigInt(1) << bits) - 1)
        val read = cycle % 4 != 0
        val write = cycle % 2 == 0
        dut.io.lookup.valid.poke(read.B)
        dut.io.lookup.bits.address.poke(query.U)
        dut.io.lookup.bits.offset.poke(offset.S)
        dut.io.lookup.bits.ptr.poke((cycle % 4).U)
        dut.io.write.valid.poke(write.B)
        dut.io.write.bits.poke(writeAddress.U)
        dut.io.write.ready.expect((!read).B)
        if (read) {
          val (index, tag) = mapping(target)
          pending.enqueue((cycle + 2, cycle % 4, golden.get(index).contains(tag)))
        }
        if (write && !read) {
          val (index, tag) = mapping(writeAddress)
          golden(index) = tag
        }
        dut.clock.step()
      }
      dut.io.write.valid.poke(false.B)
      dut.io.lookup.valid.poke(false.B)
      for (cycle <- 160 until 163) {
        pending.headOption.filter(_._1 == cycle).foreach { case (_, ptr, hit) =>
          dut.io.result.valid.expect(true.B)
          dut.io.result.bits.ptr.expect(ptr.U)
          dut.io.result.bits.hit.expect(hit.B)
          pending.dequeue()
        }
        dut.clock.step()
      }
      pending shouldBe empty
    }
  }

  it should "sample the original tag before a conflicting write on the result cycle" in {
    val params = BOPParameters(rrTableEntries = 8, rrTagBits = 6, offsetList = Seq(2))
    test(new RecentRequestTable(24, params)) { dut =>
      dut.io.lookup.valid.poke(false.B)
      dut.io.write.valid.poke(true.B)
      dut.io.write.bits.poke(0.U)
      dut.clock.step()

      dut.io.write.valid.poke(false.B)
      dut.io.lookup.valid.poke(true.B)
      dut.io.lookup.bits.address.poke(128.U)
      dut.io.lookup.bits.offset.poke(2.S)
      dut.io.lookup.bits.ptr.poke(0.U)
      dut.clock.step()
      dut.io.result.valid.expect(false.B)

      // Lines 0 and 9 hash to index 0 and carry different tags.
      dut.io.lookup.valid.poke(false.B)
      dut.io.write.valid.poke(true.B)
      dut.io.write.bits.poke((9 * 64).U)
      dut.io.write.ready.expect(true.B)
      dut.clock.step()
      dut.io.result.valid.expect(true.B)
      dut.io.result.bits.hit.expect(true.B)

      dut.io.write.valid.poke(false.B)
      dut.io.lookup.valid.poke(true.B)
      dut.clock.step()
      dut.io.lookup.valid.poke(false.B)
      dut.clock.step()
      dut.io.result.valid.expect(true.B)
      dut.io.result.bits.hit.expect(false.B)
    }
  }

  it should "use the CPL2 small-address fallback without zero-width fields" in {
    val params = BOPParameters()
    params.effectiveEntries(12) shouldBe 2
    params.effectiveTagBits(12) shouldBe 5
    test(new RecentRequestTable(12, params)) { dut =>
      dut.io.lookup.valid.poke(false.B)
      dut.io.write.valid.poke(true.B)
      dut.io.write.bits.poke(256.U)
      dut.clock.step()
      dut.io.write.valid.poke(false.B)
      dut.io.lookup.valid.poke(true.B)
      dut.io.lookup.bits.address.poke(384.U)
      dut.io.lookup.bits.offset.poke(2.S)
      dut.io.lookup.bits.ptr.poke(0.U)
      dut.clock.step()
      dut.io.lookup.valid.poke(false.B)
      dut.clock.step()
      dut.io.result.valid.expect(true.B)
      dut.io.result.bits.hit.expect(true.B)
    }
  }
}

package anserl2.compactchi

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class TlRefillLookaheadSpec extends AnyFlatSpec with ChiselScalatestTester {
  for (stall <- Seq(false, true)) {
    it should s"hint for the reserved next refill and keep its source under backpressure ($stall)" in {
      val c = CompactChiParams(tagAliasBits = 1)
      test(new TlUpstreamDPort(c, refillLookahead = true)) { dut =>
        val hint = dut.io.refillHint.get
        dut.io.keywordSources.get.poke((1 << 9).U)
        dut.io.d.ready.poke(false.B)
        dut.io.grant.valid.poke(false.B)
        dut.io.evictAck.valid.poke(false.B)
        dut.io.writebackAck.valid.poke(false.B)
        dut.io.grantData.valid.poke(false.B)
        dut.clock.step()

        def beat(sink: Int, source: Int, dataId: Int): Unit = {
          val in = dut.io.grantData
          in.bits.opcode.poke(TlCompactChiMap.D.GrantData.U)
          in.bits.param.poke(1.U)
          in.bits.size.poke(6.U)
          in.bits.sink.poke(sink.U)
          in.bits.source.poke(source.U)
          in.bits.dataId.poke(dataId.U)
          in.bits.data.poke((source * 16 + dataId).U)
          in.valid.poke(true.B)
          in.ready.expect(true.B)
          hint.valid.expect(false.B)
          dut.clock.step()
          in.valid.poke(false.B)
        }
        beat(0, 3, 1)
        dut.io.d.valid.expect(false.B)
        beat(0, 3, 0)
        beat(1, 9, 0)
        beat(1, 9, 1)

        dut.io.d.ready.poke(true.B)
        dut.io.d.bits.source.expect(3.U)
        dut.io.d.bits.data.expect(48.U)
        hint.valid.expect(true.B)
        hint.bits.source.expect(9.U)
        hint.bits.keyword.expect(true.B)
        dut.clock.step()
        if (stall) {
          dut.io.d.ready.poke(false.B)
          for (_ <- 0 until 4) {
            hint.valid.expect(false.B)
            dut.io.d.bits.source.expect(3.U)
            dut.io.d.bits.data.expect(49.U)
            dut.clock.step()
          }
          dut.io.d.ready.poke(true.B)
        }
        dut.io.d.bits.data.expect(49.U)
        hint.valid.expect(false.B)
        // A response becoming eligible after the hint cannot steal its D slot.
        dut.io.evictAck.bits.source.poke(12.U)
        dut.io.evictAck.bits.opcode.poke(TlCompactChiMap.D.ReleaseAck.U)
        dut.io.evictAck.valid.poke(true.B)
        dut.clock.step()
        for (data <- Seq(145, 144)) {
          dut.io.d.valid.expect(true.B)
          dut.io.d.bits.source.expect(9.U)
          dut.io.d.bits.data.expect(data.U)
          hint.valid.expect(false.B)
          dut.io.evictAck.ready.expect(false.B)
          dut.clock.step()
        }
        dut.io.d.bits.source.expect(12.U)
        dut.io.evictAck.ready.expect(true.B)
        dut.clock.step()
        dut.io.evictAck.valid.poke(false.B)
        dut.io.d.valid.expect(false.B)
      }
    }
  }
}

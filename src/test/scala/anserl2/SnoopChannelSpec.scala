package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SnoopChannelSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "hold an upstream Compact CHI Snoop under backpressure" in {
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHITXSNP(c)) { dut =>
      dut.io.l2NodeId.poke(3.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.address.poke("h12345678000".U)
      dut.io.task.bits.chiOpcode.poke(CompactChiOpcode.Snp.SnpToInvalid)
      dut.io.task.bits.targetID.poke(5.U)
      dut.io.task.bits.snoopTxnID.poke(7.U)
      dut.io.snp.ready.poke(false.B)
      dut.io.snp.valid.expect(true.B)
      dut.io.task.ready.expect(false.B)
      dut.io.snp.bits.srcID.expect(3.U)
      dut.io.snp.bits.tgtID.expect(5.U)
      dut.io.snp.bits.txnID.expect(7.U)
      dut.io.snp.bits.addr.expect((BigInt("12345678000", 16) >> 3).U)
      dut.clock.step()
      dut.io.snp.bits.txnID.expect(7.U)
      dut.io.snp.ready.poke(true.B)
      dut.io.task.ready.expect(true.B)
    }
  }
}

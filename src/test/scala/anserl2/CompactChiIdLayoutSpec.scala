package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CompactChiIdLayoutSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "accept legal cacheable and MMIO layouts while exempting PCrdGrant" in {
    test(new CompactChiIdGuard()) { dut =>
      dut.io.upRspDbid.poke("b00000101".U) // prefix 0, slice 1, local 5
      dut.io.upDatDbid.poke("b10000000".U) // reserved upstream MMIO DBID
      dut.io.downRspTxn.poke("b00000000101".U) // cacheable prefix 0, slice 1, local 1
      dut.io.downDatTxn.poke("b100000000000".U) // downstream MMIO namespace
      dut.io.downRspPcrdGrant.poke(false.B)
      dut.io.upRspValid.expect(true.B)
      dut.io.upDatValid.expect(true.B)
      dut.io.downRspValid.expect(true.B)
      dut.io.downDatValid.expect(true.B)
      dut.io.downRspPcrdGrant.poke(true.B)
      dut.io.downRspTxn.poke("hfff".U)
      dut.io.downRspValid.expect(true.B)
    }
  }

  it should "reject reserved prefixes and noncanonical MMIO IDs" in {
    test(new CompactChiIdGuard()) { dut =>
      dut.io.upRspDbid.poke("b10000000".U)
      dut.io.upDatDbid.poke("b10000001".U)
      dut.io.downRspTxn.poke("b01000000001".U)
      dut.io.downDatTxn.poke("b10000000001".U)
      dut.io.downRspPcrdGrant.poke(false.B)
      dut.io.upRspValid.expect(false.B)
      dut.io.upDatValid.expect(false.B)
      dut.io.downRspValid.expect(false.B)
      dut.io.downDatValid.expect(false.B)
    }
  }
}

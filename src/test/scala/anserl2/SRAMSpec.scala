package anserl2

import anserl2.utils.SRAM
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SRAMSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "read back written data one cycle later" in {
    test(new SRAM(16, 64, debug = true)) { dut =>
      dut.io.flip.valid.poke(false.B)
      dut.io.flip.bits.addr.poke(0.U)
      dut.io.flip.bits.bit.poke(0.U)
      dut.io.observeAddr.poke(3.U)
      dut.io.ren.poke(false.B)
      dut.io.wen.poke(true.B)
      dut.io.waddr.poke(3.U)
      dut.io.wdata.poke("hdeadbeef".U)
      dut.clock.step()
      dut.io.wen.poke(false.B)
      dut.io.ren.poke(true.B)
      dut.io.raddr.poke(3.U)
      dut.clock.step()
      dut.io.rdata.expect("hdeadbeef".U)
      dut.io.observedData.expect("hdeadbeef".U)
      dut.io.observedError.expect(false.B)
      dut.io.error.expect(false.B)
      dut.io.ren.poke(false.B)
      dut.clock.step()
      dut.io.rdata.expect(0.U)
    }
  }

  it should "keep observed outputs constant zero unless debug is enabled" in {
    test(new SRAM(16, 64)) { dut =>
      dut.io.flip.valid.poke(false.B)
      dut.io.flip.bits.addr.poke(0.U)
      dut.io.flip.bits.bit.poke(0.U)
      dut.io.observeAddr.poke(3.U)
      dut.io.ren.poke(false.B)
      dut.io.wen.poke(true.B)
      dut.io.waddr.poke(3.U)
      dut.io.wdata.poke("hdeadbeef".U)
      dut.clock.step()
      dut.io.wen.poke(false.B)
      dut.io.observedData.expect(0.U)
      dut.io.observedError.expect(false.B)
    }
  }

  it should "correct a single-bit fault silently" in {
    test(new SRAM(16, 64, ecc = true)) { dut =>
      dut.io.ren.poke(false.B)
      dut.io.wen.poke(true.B)
      dut.io.waddr.poke(5.U)
      dut.io.wdata.poke("habcd".U)
      dut.io.flip.valid.poke(true.B)
      dut.io.flip.bits.addr.poke(5.U)
      dut.io.observeAddr.poke(5.U)
      dut.io.flip.bits.bit.poke(2.U)
      dut.clock.step()
      dut.io.wen.poke(false.B)
      dut.io.flip.valid.poke(false.B)
      dut.io.ren.poke(true.B)
      dut.io.raddr.poke(5.U)
      dut.clock.step()
      // the flipped data bit is corrected; no error is raised
      dut.io.rdata.expect("habcd".U)
      dut.io.error.expect(false.B)
    }
  }

  it should "flag an uncorrectable fault exactly once" in {
    test(new SRAM(16, 64, ecc = true)) { dut =>
      dut.io.ren.poke(false.B)
      dut.io.wen.poke(true.B)
      dut.io.waddr.poke(7.U)
      dut.io.wdata.poke("h1234".U)
      dut.io.flip.valid.poke(true.B)
      dut.io.flip.bits.addr.poke(7.U)
      dut.io.observeAddr.poke(7.U)
      // flip a check bit so the syndrome points outside the data: SECDED
      // reports uncorrectable
      dut.io.flip.bits.bit.poke(70.U)
      dut.clock.step()
      dut.io.wen.poke(false.B)
      dut.io.flip.valid.poke(false.B)
      dut.io.ren.poke(true.B)
      dut.io.raddr.poke(7.U)
      dut.clock.step()
      dut.io.error.expect(true.B)
      dut.io.ren.poke(false.B)
      dut.clock.step()
      // asserted for exactly the read-data cycle
      dut.io.error.expect(false.B)
    }
  }
}

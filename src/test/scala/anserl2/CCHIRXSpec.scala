package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CCHIRXSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "dispatch upstream CompAck and Snoop responses" in {
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHIRXRSP(c)) { dut =>
      dut.io.rsp.valid.poke(true.B)
      dut.io.rsp.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
      dut.io.rsp.bits.srcID.poke(4.U)
      dut.io.rsp.bits.txnID.poke(9.U)
      dut.io.rsp.bits.traceTag.poke(true.B)
      dut.io.compAck.ready.poke(true.B)
      dut.io.snpResp.ready.poke(true.B)
      dut.io.compAck.valid.expect(true.B)
      dut.io.compAck.bits.srcID.expect(4.U)
      dut.io.compAck.bits.txnID.expect(9.U)
      dut.io.compAck.bits.traceTag.expect(true.B)
      dut.io.compAck.ready.poke(false.B)
      dut.io.compAck.valid.expect(false.B)
      dut.clock.step(3)
      dut.io.compAck.ready.poke(true.B)
      dut.io.compAck.bits.traceTag.expect(true.B)
      dut.io.snpResp.valid.expect(false.B)

      dut.io.rsp.bits.opcode.poke(CompactChiOpcode.Rsp.SnpResp)
      dut.io.rsp.bits.resp.poke(2.U)
      dut.io.snpResp.valid.expect(true.B)
      dut.io.snpResp.bits.resp.expect(2.U)
      dut.io.snpResp.bits.traceTag.expect(true.B)
      dut.io.rsp.bits.traceTag.poke(false.B)
      dut.io.snpResp.bits.traceTag.expect(false.B)
      dut.io.compAck.valid.expect(false.B)
    }
  }

  it should "forward upstream data beats with their transaction identity" in {
    val c = CompactChiParams(tagAliasBits = 1)
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new CCHIRXDAT(c, p)) { dut =>
      dut.io.dat.valid.poke(true.B)
      dut.io.dat.bits.opcode.poke(CompactChiOpcode.Dat.CopyBackWrData)
      dut.io.dat.bits.srcID.poke(3.U)
      dut.io.dat.bits.txnID.poke(7.U)
      dut.io.dat.bits.dataID.poke(1.U)
      dut.io.dat.bits.data.poke("hdeadbeef".U)
      dut.io.dat.bits.traceTag.poke(true.B)
      dut.io.dataResp.valid.expect(true.B)
      dut.io.dataResp.bits.opcode.expect(CompactChiOpcode.Dat.CopyBackWrData)
      dut.io.dataResp.bits.txnID.expect(7.U)
      dut.io.dataResp.bits.dataID.expect(1.U)
      dut.io.dataResp.bits.data.expect("hdeadbeef".U)
      dut.io.dataResp.bits.traceTag.expect(true.B)
      dut.io.dat.bits.traceTag.poke(false.B)
      dut.io.dataResp.bits.traceTag.expect(false.B)
    }
  }
}

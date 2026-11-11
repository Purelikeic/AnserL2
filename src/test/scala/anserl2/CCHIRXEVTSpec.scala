package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CCHIRXEVTSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "convert Evict and WriteBackFull events" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHIRXEVT(c, p)) { dut =>
      dut.io.task.ready.poke(true.B)
      dut.io.evt.valid.poke(true.B)
      dut.io.evt.bits.opcode.poke(CompactChiOpcode.Evt.Evict)
      dut.io.evt.bits.addr.poke("h12345000".U)
      dut.io.evt.bits.srcID.poke(3.U)
      dut.io.evt.bits.tgtID.poke(4.U)
      dut.io.evt.bits.txnID.poke(5.U)
      dut.io.evt.bits.wayValid.poke(true.B)
      dut.io.evt.bits.way.poke(1.U)
      dut.io.task.bits.opcode.expect(InternalOpcode.Evict)
      dut.io.task.bits.writeBackFull.expect(false.B)
      dut.io.task.bits.srcID.expect(3.U)
      dut.io.task.bits.wayMask.expect("b11".U)


      dut.io.evt.bits.opcode.poke(CompactChiOpcode.Evt.WriteBackFull)
      dut.io.task.bits.opcode.expect(InternalOpcode.WriteBackFull)
      dut.io.task.bits.writeBackFull.expect(true.B)
    }
  }
}

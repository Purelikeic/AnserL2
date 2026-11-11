package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CCHITXDATSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "send the critical beat first and hold each flit under backpressure" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHITXDAT(c, p)) { dut =>
      dut.io.l2NodeId.poke(7.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.task.srcID.poke(3.U)
      dut.io.task.bits.task.txnID.poke(9.U)
      dut.io.task.bits.task.off.poke(0.U)
      dut.io.task.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.task.bits.task.expCompData.poke(false.B)
      dut.io.task.bits.task.dbID.poke(4.U)
      dut.io.task.bits.task.upstreamTraceTag.poke(true.B)
      dut.io.task.bits.task.traceTag.poke(false.B)
      dut.io.task.bits.data.data(0).poke("h1111".U)
      dut.io.task.bits.data.data(1).poke("h2222".U)
      dut.io.dat.ready.poke(false.B)
      dut.io.dat.valid.expect(true.B)
      dut.io.dat.bits.dataID.expect(0.U)
      dut.io.dat.bits.data.expect("h1111".U)
      dut.clock.step()

      dut.io.task.valid.poke(false.B)
      dut.io.dat.valid.expect(true.B)
      dut.io.dat.bits.dataID.expect(0.U)
      dut.io.dat.bits.data.expect("h1111".U)
      dut.io.dat.bits.tgtID.expect(3.U)
      dut.io.dat.bits.srcID.expect(7.U)
      dut.io.dat.bits.dbID.expect(4.U)
      dut.io.dat.bits.traceTag.expect(true.B)
      dut.clock.step()
      dut.io.dat.bits.dataID.expect(0.U)
      dut.io.dat.bits.data.expect("h1111".U)

      dut.io.dat.ready.poke(true.B)
      dut.clock.step()
      dut.io.dat.valid.expect(true.B)
      dut.io.dat.bits.dataID.expect(1.U)
      dut.io.dat.bits.data.expect("h2222".U)
      dut.io.dat.bits.traceTag.expect(true.B)
      dut.clock.step()
      dut.io.dat.valid.expect(false.B)
    }
  }

  it should "reverse beat order when the request offset selects the upper beat" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHITXDAT(c, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.task.off.poke("b100000".U)
      dut.io.task.bits.data.data(0).poke("haaaa".U)
      dut.io.task.bits.data.data(1).poke("hbbbb".U)
      dut.io.dat.ready.poke(true.B)
      dut.io.dat.valid.expect(true.B)
      dut.io.dat.bits.dataID.expect(1.U)
      dut.io.dat.bits.data.expect("hbbbb".U)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.task.ready.expect(false.B)
      dut.io.dat.valid.expect(true.B)
      dut.io.dat.bits.dataID.expect(0.U)
      dut.io.dat.bits.data.expect("haaaa".U)
      dut.clock.step()
      dut.io.dat.valid.expect(false.B)
      dut.io.task.ready.expect(true.B)
    }
  }

  it should "send a single critical refill beat without waiting for the other beat" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHITXDAT(c, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.task.bits.task.off.poke(0.U)
      dut.io.task.bits.task.beatMask.poke(2.U)
      dut.io.task.bits.data.data(0).poke("h1111".U)
      dut.io.task.bits.data.data(1).poke("h2222".U)
      dut.io.dat.ready.poke(true.B)
      dut.io.dat.valid.expect(true.B)
      dut.io.dat.bits.dataID.expect(1.U)
      dut.io.dat.bits.data.expect("h2222".U)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.dat.valid.expect(false.B)
      dut.io.task.ready.expect(true.B)
    }
  }
}

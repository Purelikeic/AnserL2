package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CHITXDATSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "serialize downstream data with stable backpressure behavior" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams()
    test(new CHITXDAT(c, p)) { dut =>
      dut.io.l2NodeId.poke(5.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.task.tgtID.poke(9.U)
      dut.io.task.bits.task.txnID.poke(4.U)
      dut.io.task.bits.task.chiOpcode.poke(0.U)
      dut.io.task.bits.data.data(0).poke("h1111".U)
      dut.io.task.bits.data.data(1).poke("h2222".U)
      dut.io.dat.ready.poke(false.B)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.dat.valid.expect(true.B)
      dut.io.dat.bits.srcID.expect(5.U)
      dut.io.dat.bits.tgtID.expect(9.U)
      dut.io.dat.bits.dataID.expect(0.U)
      dut.io.dat.bits.data.expect("h1111".U)
      dut.clock.step()
      dut.io.dat.bits.dataID.expect(0.U)
      dut.io.dat.ready.poke(true.B)
      dut.clock.step()
      dut.io.dat.bits.dataID.expect(2.U)
      dut.io.dat.bits.data.expect("h2222".U)
      dut.clock.step()
      dut.io.dat.valid.expect(false.B)
    }
  }
}

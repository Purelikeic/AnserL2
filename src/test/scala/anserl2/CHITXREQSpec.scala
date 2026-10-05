package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CHITXREQSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "encode task address and request context" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    val d = ChiParams()
    test(new CHITXREQ(d, p)) { dut =>
      dut.io.l2NodeId.poke(6.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.tag.poke("h12345".U)
      dut.io.task.bits.set.poke(2.U)
      dut.io.task.bits.off.poke("h20".U)
      dut.io.task.bits.txnID.poke(7.U)
      dut.io.task.bits.tgtID.poke(11.U)
      dut.io.task.bits.chiOpcode.poke("h12".U)
      dut.io.task.bits.size.poke(6.U)
      dut.io.task.bits.expCompData.poke(true.B)
      dut.io.task.bits.allowRetry.poke(true.B)
      dut.io.task.bits.pCrdType.poke(0.U)
      dut.io.req.ready.poke(false.B)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.req.valid.expect(true.B)
      dut.io.req.bits.srcID.expect(6.U)
      dut.io.req.bits.tgtID.expect(11.U)
      dut.io.req.bits.txnID.expect(7.U)
      dut.io.req.bits.opcode.expect("h12".U)
      dut.io.req.bits.addr.expect("h12345a0".U)
      dut.io.req.bits.expCompAck.expect(true.B)
      dut.io.req.bits.allowRetry.expect(true.B)
      dut.io.req.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.expect(false.B)
    }
  }
}

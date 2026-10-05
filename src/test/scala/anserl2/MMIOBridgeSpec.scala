package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MMIOBridgeSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "forward ReadNoSnp and return Compact CHI data" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadNoSnp)
      dut.io.req.bits.addr.poke("h1000".U)
      dut.io.req.bits.size.poke(5.U)
      dut.io.req.bits.srcID.poke(3.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(7.U)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.upDat.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.io.downReq.valid.expect(true.B)
      dut.io.downReq.bits.opcode.expect(DownstreamOpcode.ReadNoSnp)
      dut.io.downReq.bits.addr.expect("h1000".U)
      dut.io.downReq.bits.txnID.expect((BigInt(1) << (d.txnIdBits - 1)).U)
      dut.clock.step()
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke("hdeadbeef".U)
      dut.io.downDat.bits.resp.poke(0.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)
      dut.io.upDat.valid.expect(true.B)
      dut.io.upDat.bits.txnID.expect(7.U)
      dut.io.upDat.bits.tgtID.expect(3.U)
      dut.io.upDat.bits.data.expect("hdeadbeef".U)
    }
  }
}

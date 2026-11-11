package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MMIORXBufferSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "retain both separated 64B data packets through receipt completion and upstream stalls" in {
    // SPEC: IHI0050E.b §14.2.1: granted credits cannot be revoked on stalls.
    // The AnserL2 64B extension reserves two packets. §13.10.17/50 identify
    // separated data/completion and each packet's DataID independently.
    val c = CompactChiParams(tagAliasBits = 1)
    val d = ChiParams()
    val p = CacheParams(capacityBytes = 1024, ways = 2, mmioBridgeSize = 2)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
      dut.io.req.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(false.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadNoSnp)
      dut.io.req.bits.txnID.poke(77.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.addr.poke(0x5000.U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.order.poke(2.U)
      dut.io.req.bits.traceTag.poke(true.B)
      dut.io.req.valid.poke(true.B)
      dut.io.req.ready.expect(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.io.downReq.valid.expect(true.B)
      val txn = dut.io.downReq.bits.txnID.peek().litValue
      dut.clock.step()
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(0x0b.U)
      dut.io.downDat.bits.txnID.poke(txn.U)
      dut.io.downDat.bits.srcID.poke(8.U)
      dut.io.downDat.bits.tgtID.poke(1.U)
      dut.io.downDat.bits.traceTag.poke(true.B)
      dut.io.downDat.bits.resp.poke(0.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      for ((id, data, poison) <- Seq((2, 0xbbbb, 1), (0, 0xaaaa, 0))) {
        dut.io.downDat.bits.dataID.poke(id.U)
        dut.io.downDat.bits.data.poke(data.U)
        dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(data).U)
        dut.io.downDat.bits.poison.poke(poison.U)
        dut.io.downDat.ready.expect(true.B)
        dut.clock.step()
      }
      dut.io.downDat.valid.poke(false.B)
      dut.io.upDat.valid.expect(false.B)
      dut.io.downRsp.bits.txnID.poke(txn.U)
      dut.io.downRsp.bits.srcID.poke(8.U)
      dut.io.downRsp.bits.tgtID.poke(1.U)
      dut.io.downRsp.bits.traceTag.poke(true.B)
      dut.io.downRsp.bits.respErr.poke(0.U)
      dut.io.downRsp.bits.opcode.poke(0x0b.U)
      dut.io.downRsp.valid.poke(true.B)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      dut.io.upDat.valid.expect(false.B)
      dut.io.downRsp.bits.opcode.poke(0x08.U)
      dut.io.downRsp.valid.poke(true.B)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      for (_ <- 0 until 3) {
        dut.io.upDat.valid.expect(true.B)
        dut.io.upDat.bits.dataID.expect(1.U)
        dut.io.upDat.bits.data.expect(0xbbbb.U)
        dut.clock.step()
      }
      dut.io.upDat.ready.poke(true.B)
      for ((id, data, error) <- Seq((1, 0xbbbb, 2), (0, 0xaaaa, 0))) {
        dut.io.upDat.valid.expect(true.B)
        dut.io.upDat.bits.txnID.expect(77.U)
        dut.io.upDat.bits.srcID.expect(1.U)
        dut.io.upDat.bits.tgtID.expect(2.U)
        dut.io.upDat.bits.dataID.expect(id.U)
        dut.io.upDat.bits.data.expect(data.U)
        dut.io.upDat.bits.respErr.expect(error.U)
        dut.io.upDat.bits.traceTag.expect(true.B)
        dut.clock.step()
      }
      dut.io.upDat.valid.expect(false.B)
      dut.io.busy.expect(false.B)
    }
  }
}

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
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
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

  it should "complete a WriteNoSnp transaction" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MMIOBridge(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.WriteNoSnpPtl)
      dut.io.req.bits.addr.poke("h2000".U)
      dut.io.req.bits.size.poke(5.U)
      dut.io.req.bits.srcID.poke(3.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(8.U)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.io.upRsp.valid.expect(true.B)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.CompDBIDResp)
      val writeDBID = dut.io.upRsp.bits.dbID.peek().litValue
      dut.clock.step()

      dut.io.upDatIn.valid.poke(true.B)
      dut.io.upDatIn.bits.opcode.poke(CompactChiOpcode.Dat.NonCopyBackWrData)
      dut.io.upDatIn.bits.txnID.poke(writeDBID.U)
      dut.io.upDatIn.bits.dataID.poke(0.U)
      dut.io.upDatIn.bits.data.poke("hcafebabe".U)
      dut.clock.step()
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.valid.expect(true.B)
      dut.io.downReq.bits.opcode.expect(DownstreamOpcode.WriteNoSnpPtl)
      dut.clock.step()

      dut.io.downRsp.valid.poke(true.B)
      dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.DBIDResp)
      dut.io.downRsp.bits.srcID.poke(9.U)
      dut.io.downRsp.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downTxDat.valid.expect(true.B)
      dut.io.downTxDat.bits.opcode.expect(DownstreamDataOpcode.NonCopyBackWrData)
      dut.io.downTxDat.bits.tgtID.expect(9.U)
      dut.io.downTxDat.bits.txnID.expect(12.U)
      dut.io.downTxDat.bits.data.expect("hcafebabe".U)
      dut.clock.step()

      dut.io.downRsp.valid.poke(true.B)
      dut.io.downRsp.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.clock.step()
      dut.io.downRsp.valid.poke(false.B)
      dut.io.upRsp.valid.expect(true.B)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
      dut.io.upRsp.bits.txnID.expect(8.U)
    }
  }
}

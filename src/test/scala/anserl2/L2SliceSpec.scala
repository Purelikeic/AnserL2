package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class L2SliceSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "route an upstream request through buffering, arbitration, and directory" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Slice(c, d, p)) { dut =>
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.l2NodeId.poke(1.U)
      dut.io.flush.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downRsp.bits.txnID.poke(0.U)
      dut.io.downRsp.bits.srcID.poke(0.U)
      dut.io.downRsp.bits.tgtID.poke(0.U)
      dut.io.downRsp.bits.opcode.poke(0.U)
      dut.io.downRsp.bits.dbID.poke(0.U)
      dut.io.downRsp.bits.respErr.poke(0.U)
      dut.io.downRsp.bits.resp.poke(0.U)
      dut.io.downRsp.bits.cBusy.poke(0.U)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downDat.bits.txnID.poke(0.U)
      dut.io.downDat.bits.srcID.poke(0.U)
      dut.io.downDat.bits.tgtID.poke(0.U)
      dut.io.downDat.bits.opcode.poke(0.U)
      dut.io.downDat.bits.dbID.poke(0.U)
      dut.io.downDat.bits.homeNID.poke(0.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      dut.io.downDat.bits.resp.poke(0.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke(0.U)
      dut.io.vaddr.poke(0.U)
      dut.clock.step(3)

      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke("h1234000".U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(4.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.io.req.ready.expect(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      var sawTask = false
      var sawDir = false
      for (_ <- 0 until 6) {
        sawTask = sawTask || dut.io.taskToPipe_s2.valid.peek().litToBoolean
        sawDir = sawDir || dut.io.dirResp_s3.valid.peek().litToBoolean
        dut.clock.step()
      }
      sawTask shouldBe true
      sawDir shouldBe true
    }
  }

  it should "complete a miss through downstream refill and upstream data" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Slice(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.flush.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downRsp.bits.txnID.poke(0.U)
      dut.io.downRsp.bits.srcID.poke(0.U)
      dut.io.downRsp.bits.tgtID.poke(0.U)
      dut.io.downRsp.bits.opcode.poke(0.U)
      dut.io.downRsp.bits.dbID.poke(0.U)
      dut.io.downRsp.bits.respErr.poke(0.U)
      dut.io.downRsp.bits.resp.poke(0.U)
      dut.io.downRsp.bits.cBusy.poke(0.U)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downDat.bits.txnID.poke(0.U)
      dut.io.downDat.bits.srcID.poke(0.U)
      dut.io.downDat.bits.tgtID.poke(0.U)
      dut.io.downDat.bits.opcode.poke(0.U)
      dut.io.downDat.bits.dbID.poke(0.U)
      dut.io.downDat.bits.homeNID.poke(0.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      dut.io.downDat.bits.resp.poke(0.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke(0.U)
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.vaddr.poke(0.U)
      dut.clock.step(3)

      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke("h1234000".U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(4.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)

      var sawDownReq = false
      for (_ <- 0 until 6) {
        sawDownReq = sawDownReq || dut.io.downReq.valid.peek().litToBoolean
        dut.clock.step()
      }
      sawDownReq shouldBe true

      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.txnID.poke(0.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke("h1111".U)
      dut.clock.step()
      dut.io.downDat.bits.dataID.poke(2.U)
      dut.io.downDat.bits.data.poke("h2222".U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)

      var sawUpData = false
      for (_ <- 0 until 10) {
        sawUpData = sawUpData || dut.io.upDat.valid.peek().litToBoolean
        dut.clock.step()
      }
      sawUpData shouldBe true
    }
  }

  it should "return a downstream Snoop response for an invalid directory line" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Slice(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.flush.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.vaddr.poke(0.U)
      dut.clock.step(3)

      dut.io.downSnp.valid.poke(true.B)
      dut.io.downSnp.bits.addr.poke((BigInt("12345000", 16) >> 3).U)
      dut.io.downSnp.bits.srcID.poke(4.U)
      dut.io.downSnp.bits.txnID.poke(6.U)
      dut.io.downSnp.bits.opcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.downSnp.bits.fwdNID.poke(0.U)
      dut.io.downSnp.bits.fwdTxnID.poke(0.U)
      dut.io.downSnp.bits.retToSrc.poke(false.B)
      var sawRsp = false
      for (_ <- 0 until 10) {
        sawRsp = sawRsp || dut.io.downTxRsp.valid.peek().litToBoolean
        dut.clock.step()
      }
      sawRsp shouldBe true
    }
  }
}

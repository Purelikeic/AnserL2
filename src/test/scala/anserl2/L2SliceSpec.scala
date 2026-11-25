package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import circt.stage.ChiselStage
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class L2SliceSpec extends AnyFlatSpec with IndexedTreadleTester with Matchers {
  it should "reject a downstream address width that does not match the cache" in {
    val error = intercept[IllegalArgumentException] {
      ChiselStage.emitCHIRRTL(new L2Slice(CompactChiParams(tagAliasBits = 1),
        ChiParams(addrBits = 44), CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)))
    }
    error.getMessage should include ("downstream CHI address width")
  }

  it should "reject a single MSHR when one entry is reserved for snoops" in {
    val error = intercept[IllegalArgumentException] {
      ChiselStage.emitCHIRRTL(new L2Slice(CompactChiParams(tagAliasBits = 1),
        ChiParams(), CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 1)))
    }
    error.getMessage should include ("at least two MSHRs")
  }

  it should "route an upstream request through buffering, arbitration, and directory" taggedAs(FocusedTest, SlowTest) in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
    val d = ChiParams()
    test(new L2Slice(c, d, p)) { dut =>
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.l2NodeId.poke(1.U)
      dut.io.prefetchTrain.ready.poke(true.B)
      dut.io.prefetchResp.ready.poke(true.B)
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
    val d = ChiParams()
    test(new L2Slice(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.prefetchTrain.ready.poke(true.B)
      dut.io.prefetchResp.ready.poke(true.B)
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
      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.txnID.poke(0.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke("h1111".U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(BigInt("1111", 16)).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.clock.step()
      dut.io.downDat.bits.dataID.poke(2.U)
      dut.io.downDat.bits.data.poke("h2222".U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(BigInt("2222", 16)).U)
      dut.io.downDat.bits.poison.poke(0.U)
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
    val d = ChiParams()
    test(new L2Slice(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.prefetchTrain.ready.poke(true.B)
      dut.io.prefetchResp.ready.poke(true.B)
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

  it should "hold upstream data under a stalled sink and drain it exactly once" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
    val d = ChiParams()
    test(new L2Slice(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.prefetchTrain.ready.poke(true.B)
      dut.io.prefetchResp.ready.poke(true.B)
      dut.io.flush.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(false.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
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
      for (_ <- 0 until 10 if !sawDownReq) {
        sawDownReq = dut.io.downReq.valid.peek().litToBoolean
        dut.clock.step()
      }
      sawDownReq shouldBe true

      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.txnID.poke(0.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke("h1111".U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(BigInt("1111", 16)).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.clock.step()
      dut.io.downDat.bits.dataID.poke(2.U)
      dut.io.downDat.bits.data.poke("h2222".U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(BigInt("2222", 16)).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)

      // The sink stays stalled: the first CompData beat must appear and be
      // held stable for many cycles without being dropped or altered. The
      // downstream CompAck is independent of the upstream forwarding and
      // may retire while the sink is stalled.
      var heldCycles = 0
      var responseDbid = BigInt(-1)
      var sawAck = false
      for (_ <- 0 until 30) {
        if (dut.io.upDat.valid.peek().litToBoolean) {
          dut.io.upDat.bits.txnID.expect(4.U)
          dut.io.upDat.bits.dataID.expect(0.U)
          dut.io.upDat.bits.data.expect("h1111".U)
          responseDbid = dut.io.upDat.bits.dbID.peek().litValue
          heldCycles += 1
        }
        sawAck = sawAck || dut.io.downTxRsp.valid.peek().litToBoolean
        dut.clock.step()
      }
      heldCycles should be > 10
      sawAck shouldBe true
      dut.io.resources.mshrs.expect(0.U) // MainPipe transferred its response; the serializer/context still own it.
      dut.io.resources.serializers.expect(1.U)
      dut.io.resources.responses.expect(1.U)

      // Release the sink: both beats are delivered exactly once.
      dut.io.upDat.ready.poke(true.B)
      var beat0 = 0
      var beat1 = 0
      for (_ <- 0 until 12) {
        if (dut.io.upDat.valid.peek().litToBoolean &&
            dut.io.upDat.ready.peek().litToBoolean) {
          val id = dut.io.upDat.bits.dataID.peek().litValue.toInt
          if (id == 0) beat0 += 1
          if (id == 1) beat1 += 1
        }
        dut.clock.step()
      }
      beat0 shouldBe 1
      beat1 shouldBe 1
      // Every external output is quiet, but the upstream CompAck obligation is live.
      Seq(dut.io.upRsp.valid, dut.io.upDat.valid, dut.io.upSnp.valid,
        dut.io.downReq.valid, dut.io.downTxRsp.valid, dut.io.downTxDat.valid).foreach(_.expect(false.B))
      dut.io.resources.responses.expect(1.U)
      dut.io.resources.serializers.expect(0.U)
      dut.io.resources.mshrs.expect(0.U)
      dut.io.upRspIn.valid.poke(true.B)
      dut.io.upRspIn.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
      dut.io.upRspIn.bits.srcID.poke(2.U)
      dut.io.upRspIn.bits.txnID.poke(responseDbid.U)
      dut.io.upRspIn.ready.expect(true.B)
      dut.clock.step()
      dut.io.upRspIn.valid.poke(false.B)
      dut.clock.step(3)
      dut.io.resources.ready.expect(true.B)
      Seq(dut.io.resources.mshrs, dut.io.resources.responses, dut.io.resources.writebacks,
        dut.io.resources.requests, dut.io.resources.queues, dut.io.resources.pipeline,
        dut.io.resources.serializers, dut.io.resources.controllers, dut.io.resources.retryOwners,
        dut.io.resources.credits).foreach(_.expect(0.U))
    }
  }
}

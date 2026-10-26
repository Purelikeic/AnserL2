package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class L2CacheIntegrationSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "L2Cache integration"

  it should "handle read miss, refill, and hit" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Cache(c, d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      // Initialize
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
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

      // Scenario 1: Read miss → downstream refill → upstream CompData
      val addr = BigInt("1000", 16)
      val srcId = 2
      val txnId = 10

      // 1.1 Send ReadShared from core
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke(addr.U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(srcId.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(txnId.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.io.req.bits.traceTag.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)

      // 1.2 Expect downstream ReadNotSharedDirty
      var downTxn = BigInt(-1)
      var sawDownReq = false
      for (_ <- 0 until 20) {
        if (dut.io.downReq.valid.peek().litToBoolean && !sawDownReq) {
          dut.io.downReq.bits.opcode.expect(DownstreamOpcode.ReadNotSharedDirty)
          dut.io.downReq.bits.addr.expect((addr & ~63L).U)
          dut.io.downReq.bits.size.expect(6.U)
          downTxn = dut.io.downReq.bits.txnID.peek().litValue
          sawDownReq = true
        }
        dut.clock.step()
      }
      sawDownReq shouldBe true
      downTxn should be >= BigInt(0)

      // 1.3 Send downstream CompData (2 beats)
      val data0 = BigInt("AAAA", 16)
      val data1 = BigInt("BBBB", 16)
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.txnID.poke(downTxn.U)
      dut.io.downDat.bits.dbID.poke(0.U)
      dut.io.downDat.bits.homeNID.poke(8.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke(data0.U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(data0).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.clock.step()

      dut.io.downDat.bits.dataID.poke(2.U)  // CHI dataID: beat1=2 (not 1)
      dut.io.downDat.bits.data.poke(data1.U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(data1).U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)

      // 1.4 Expect upstream CompData (2 beats: dataID 0 and 1)
      var upBeat0 = false
      var upBeat1 = false
      for (_ <- 0 until 50) {
        if (dut.io.upDat.valid.peek().litToBoolean) {
          val dataId = dut.io.upDat.bits.dataID.peek().litValue.toInt
          dut.io.upDat.bits.opcode.expect(CompactChiOpcode.Dat.CompData)
          dut.io.upDat.bits.tgtID.expect(srcId.U)
          dut.io.upDat.bits.txnID.expect(txnId.U)
          if (dataId == 0) {
            dut.io.upDat.bits.data.expect(data0.U)
            upBeat0 = true
          } else if (dataId == 1) {
            dut.io.upDat.bits.data.expect(data1.U)
            upBeat1 = true
          }
        }
        dut.clock.step()
      }
      upBeat0 shouldBe true
      upBeat1 shouldBe true

      // 1.5 Send same address again (should hit, no downstream req)
      dut.io.downReq.ready.poke(true.B)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke(addr.U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(srcId.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke((txnId + 1).U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.io.req.bits.traceTag.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)

      // 1.6 Expect upstream CompData without downstream req
      var sawDownReqAgain = false
      var sawUpHit = false
      for (_ <- 0 until 50) {
        if (dut.io.downReq.valid.peek().litToBoolean) sawDownReqAgain = true
        if (dut.io.upDat.valid.peek().litToBoolean) {
          dut.io.upDat.bits.txnID.expect((txnId + 1).U)
          sawUpHit = true
        }
        dut.clock.step()
      }
      sawDownReqAgain shouldBe false
      sawUpHit shouldBe true

      // 1.7 Drain check: no outstanding requests
      for (_ <- 0 until 50) {
        dut.io.downReq.valid.expect(false.B)
        dut.io.upDat.valid.expect(false.B)
        dut.io.upRsp.valid.expect(false.B)
        dut.clock.step()
      }
    }
  }

  it should "handle victim eviction and writeback" in {
    val p = CacheParams(capacityBytes = 256, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Cache(c, d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      // Initialize (same as scenario 1)
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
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

      // Scenario 2a: Fill cache to capacity, trigger victim eviction
      // TODO: Fill 2 ways, then request 3rd line → expect WriteBackFull to downstream
      pending
    }
  }

  it should "handle upstream eviction event" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Cache(c, d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      // Initialize
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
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

      // Scenario 2b: L1 WriteBackFull/Evict → L2 receives EVT
      // TODO: Send EVT with dirty data → expect downstream WriteBackFull
      pending
    }
  }

  it should "handle CMO operations" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Cache(c, d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      // Initialize
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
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

      // Scenario 3: CMO clean/flush/inval
      // TODO: Fill line, send CleanShared → expect downstream WriteBackFull (if dirty)
      pending
    }
  }

  it should "handle Snoop and CompAck" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Cache(c, d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      // Initialize
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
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

      // Scenario 4: Downstream Snoop → upstream Snoop forwarding + CompAck
      // TODO: Line in UC state, receive SnpShared → forward to upstream → CompAck
      pending
    }
  }

  it should "handle ordered MMIO and multi-Home CompAck" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Cache(c, d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      // Initialize
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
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

      // Scenario 5: Ordered device read/write + multi-Home CompAck (SAM)
      // TODO: ReadNoSnp Order!=0 → expect ReadReceipt; WriteNoSnp Order!=0 → DBIDRespOrd + Comp
      pending
    }
  }
}

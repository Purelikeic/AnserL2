package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class L2CacheIntegrationSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "L2Cache integration"

  it should "handle read miss, refill, and hit" taggedAs(FocusedTest, SlowTest) in {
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

  it should "handle write miss with victim eviction" taggedAs(FocusedTest, SlowTest) in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 4, wbbReserved = 2)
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

      // Scenario 2: Fill cache then trigger replacement
      // Use addresses that map to same set (set 0, slice 0)
      val addr0 = BigInt("2000", 16)  // tag=0x10, set=0, slice=0
      val addr1 = BigInt("2400", 16)  // tag=0x12, set=0, slice=0
      val addr2 = BigInt("2800", 16)  // tag=0x14, set=0, slice=0

      // Helper to send a request
      def sendReq(addr: BigInt, txnId: Int): Unit = {
        dut.io.req.valid.poke(true.B)
        dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
        dut.io.req.bits.addr.poke(addr.U)
        dut.io.req.bits.size.poke(6.U)
        dut.io.req.bits.srcID.poke(2.U)
        dut.io.req.bits.tgtID.poke(1.U)
        dut.io.req.bits.txnID.poke(txnId.U)
        dut.io.req.bits.excl.poke(false.B)
        dut.io.req.bits.wayValid.poke(false.B)
        dut.io.req.bits.traceTag.poke(true.B)
        dut.clock.step()
        dut.io.req.valid.poke(false.B)
      }

      // Helper to respond with data
      def sendData(txnId: BigInt, data: BigInt): Unit = {
        dut.io.downDat.valid.poke(true.B)
        dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.downDat.bits.txnID.poke(txnId.U)
        dut.io.downDat.bits.dbID.poke(0.U)
        dut.io.downDat.bits.homeNID.poke(8.U)
        dut.io.downDat.bits.resp.poke(0.U)
        dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(data).U)
        dut.io.downDat.bits.poison.poke(0.U)
        // Beat 0
        dut.io.downDat.bits.dataID.poke(0.U)
        dut.io.downDat.bits.data.poke(data.U)
        dut.clock.step()
        // Beat 1
        dut.io.downDat.bits.dataID.poke(2.U)
        dut.io.downDat.bits.data.poke(data.U)
        dut.clock.step()
        dut.io.downDat.valid.poke(false.B)
      }

      // Fill way 0
      sendReq(addr0, 100)
      var downTxn0 = BigInt(-1)
      for (_ <- 0 until 30) {
        if (dut.io.downReq.valid.peek().litToBoolean && downTxn0 == -1) {
          downTxn0 = dut.io.downReq.bits.txnID.peek().litValue
        }
        dut.clock.step()
      }
      downTxn0 should not be -1
      sendData(downTxn0, BigInt("1111", 16))

      // Wait for completion and MSHR release
      for (_ <- 0 until 100) dut.clock.step()

      // Fill way 1
      sendReq(addr1, 101)
      var downTxn1 = BigInt(-1)
      for (_ <- 0 until 30) {
        if (dut.io.downReq.valid.peek().litToBoolean && downTxn1 == -1) {
          downTxn1 = dut.io.downReq.bits.txnID.peek().litValue
        }
        dut.clock.step()
      }
      downTxn1 should not be -1
      sendData(downTxn1, BigInt("2222", 16))

      // Wait for completion and MSHR release
      for (_ <- 0 until 100) dut.clock.step()

      // Trigger replacement with addr2
      sendReq(addr2, 102)

      // Expect downstream request (replacement read or victim writeback)
      var sawDownstream = false
      for (_ <- 0 until 100) {
        if (dut.io.downReq.valid.peek().litToBoolean) {
          sawDownstream = true
        }
        dut.clock.step()
      }
      sawDownstream shouldBe true
    }
  }

  it should "handle snoop invalidation" taggedAs(FocusedTest, SlowTest) in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 4, wbbReserved = 2)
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

      // Scenario 3: Snoop invalidation
      val addr = BigInt("3000", 16)
      val testData = BigInt("CAFE", 16)
      val srcId = 2
      val txnId = 200

      // 3.1 Fill cache with data (ReadShared)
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

      // Wait for downstream request
      var downTxn = BigInt(-1)
      for (_ <- 0 until 30) {
        if (dut.io.downReq.valid.peek().litToBoolean && downTxn == -1) {
          downTxn = dut.io.downReq.bits.txnID.peek().litValue
        }
        dut.clock.step()
      }
      downTxn should not be -1

      // Send downstream CompData
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.txnID.poke(downTxn.U)
      dut.io.downDat.bits.dbID.poke(0.U)
      dut.io.downDat.bits.homeNID.poke(8.U)
      dut.io.downDat.bits.resp.poke(0.U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(testData).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke(testData.U)
      dut.clock.step()
      dut.io.downDat.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)

      // Wait for upstream CompData
      for (_ <- 0 until 50) dut.clock.step()

      // 3.2 Send snoop invalidate from downstream
      val snoopTxnId = 300
      dut.io.downSnp.valid.poke(true.B)
      dut.io.downSnp.bits.opcode.poke(DownstreamSnoopOpcode.SnpCleanInvalid)
      dut.io.downSnp.bits.addr.poke((addr & ~63L).U)
      dut.io.downSnp.bits.txnID.poke(snoopTxnId.U)
      dut.io.downSnp.bits.srcID.poke(8.U)
      dut.io.downSnp.bits.fwdNID.poke(0.U)
      dut.io.downSnp.bits.fwdTxnID.poke(0.U)
      dut.io.downSnp.bits.retToSrc.poke(false.B)
      dut.io.downSnp.bits.ns.poke(false.B)
      dut.io.downSnp.bits.traceTag.poke(false.B)
      dut.clock.step()
      dut.io.downSnp.valid.poke(false.B)

      // 3.3 Expect snoop response (SnpResp)
      var sawSnoopResp = false
      for (_ <- 0 until 100) {
        if (dut.io.downTxRsp.valid.peek().litToBoolean) {
          val txn = dut.io.downTxRsp.bits.txnID.peek().litValue
          if (txn == snoopTxnId) {
            sawSnoopResp = true
          }
        }
        dut.clock.step()
      }
      sawSnoopResp shouldBe true

      // Wait for snoop processing to complete
      for (_ <- 0 until 50) dut.clock.step()
    }
  }

  it should "handle prefetch request" taggedAs(FocusedTest, SlowTest) in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 4, wbbReserved = 2)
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

      // Scenario 4: Prefetch request
      val addr = BigInt("4000", 16)
      val testData = BigInt("BEEF", 16)

      // 4.1 Send prefetch task
      dut.io.prefetchTask.valid.poke(true.B)
      dut.io.prefetchTask.bits.address.poke(addr.U)
      dut.io.prefetchTask.bits.unique.poke(false.B)
      dut.io.prefetchTask.bits.source.poke(0.U)
      dut.io.prefetchTask.bits.traceTag.poke(false.B)
      dut.clock.step()
      dut.io.prefetchTask.valid.poke(false.B)

      // 4.2 Expect downstream prefetch request (ReadNotSharedDirty or similar)
      var sawDownPrefetch = false
      var downTxn = BigInt(-1)
      for (_ <- 0 until 50) {
        if (dut.io.downReq.valid.peek().litToBoolean && !sawDownPrefetch) {
          downTxn = dut.io.downReq.bits.txnID.peek().litValue
          sawDownPrefetch = true
        }
        dut.clock.step()
      }
      sawDownPrefetch shouldBe true

      // 4.3 Send downstream CompData
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.txnID.poke(downTxn.U)
      dut.io.downDat.bits.dbID.poke(0.U)
      dut.io.downDat.bits.homeNID.poke(8.U)
      dut.io.downDat.bits.resp.poke(0.U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(testData).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke(testData.U)
      dut.clock.step()
      dut.io.downDat.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)

      // 4.4 Wait for prefetch to complete (no upstream response expected)
      for (_ <- 0 until 100) dut.clock.step()

      // 4.5 Verify prefetched data is in cache by doing a demand read
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke(addr.U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(50.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.io.req.bits.traceTag.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)

      // Should get upstream data quickly (hit, not another downstream req)
      var sawUpData = false
      var sawAnotherDownReq = false
      for (_ <- 0 until 30) {
        if (dut.io.upDat.valid.peek().litToBoolean) {
          val txn = dut.io.upDat.bits.txnID.peek().litValue
          if (txn == 50) {
            sawUpData = true
          }
        }
        if (dut.io.downReq.valid.peek().litToBoolean) {
          sawAnotherDownReq = true
        }
        dut.clock.step()
      }
      sawUpData shouldBe true
      sawAnotherDownReq shouldBe false  // Should be a hit, not another miss
    }
  }

  it should "handle MMIO request" taggedAs(FocusedTest, SlowTest) in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 4, wbbReserved = 2)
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

      // Scenario 5: MMIO request (non-cacheable)
      // For simplicity, just verify that MMIO request generates downstream request
      val mmioAddr = BigInt("80000000", 16)
      val srcId = 2
      val txnId = 60

      // 5.1 Send MMIO read request (ReadNoSnp - non-cacheable)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadNoSnp)
      dut.io.req.bits.addr.poke(mmioAddr.U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(srcId.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(txnId.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.io.req.bits.traceTag.poke(false.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)

      // 5.2 Expect downstream MMIO request
      var sawDownMMIO = false
      for (_ <- 0 until 50) {
        if (dut.io.downReq.valid.peek().litToBoolean) {
          sawDownMMIO = true
        }
        dut.clock.step()
      }
      sawDownMMIO shouldBe true
    }
  }
}


package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class L2CacheIntegrationSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "L2Cache integration"

  it should "handle read miss, refill, and hit" taggedAs(FocusedTest, SlowTest) in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams(tagAliasBits = 1)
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
    val c = CompactChiParams(tagAliasBits = 1)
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
    val c = CompactChiParams(tagAliasBits = 1)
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
    val c = CompactChiParams(tagAliasBits = 1)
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
    val c = CompactChiParams(tagAliasBits = 1)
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

  // ---------------------------------------------------------------------------
  // Top-level port model for the CMO / victim / Snoop / ordered MMIO scenarios.
  // sets = 1024 / (4 slices * 2 ways * 64 B) = 2: slice = PA[7:6], set = PA[8],
  // so addresses 0x200 apart share both Slice and set.
  private val tp = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32,
    mshrCount = 2, wbbReserved = 2)
  private val home = 8
  private case class DReq(op: BigInt, addr: BigInt, txn: BigInt, src: BigInt, tgt: BigInt,
    order: BigInt, expCompAck: Boolean)
  private case class DDat(op: BigInt, txn: BigInt, tgt: BigInt, id: Int, data: BigInt,
    resp: BigInt, fwdState: BigInt, dbID: BigInt, homeNID: BigInt)
  private case class DRsp(op: BigInt, txn: BigInt, tgt: BigInt, resp: BigInt, fwdState: BigInt)
  private case class UDat(txn: BigInt, tgt: BigInt, id: Int, data: BigInt, respErr: BigInt)
  private case class URsp(op: BigInt, txn: BigInt, tgt: BigInt, dbID: BigInt, respErr: BigInt)

  /** Downstream TxnID slice field (L2Cache.downstreamEncoded). */
  private def downSlice(txn: BigInt): Int = ((txn >> tp.mshrBits) & 3).toInt

  private class Top(dut: L2Cache) {
    val downReqs = scala.collection.mutable.ArrayBuffer.empty[DReq]
    val downDats = scala.collection.mutable.ArrayBuffer.empty[DDat]
    val downRsps = scala.collection.mutable.ArrayBuffer.empty[DRsp]
    val upDats = scala.collection.mutable.ArrayBuffer.empty[UDat]
    val upRsps = scala.collection.mutable.ArrayBuffer.empty[URsp]
    // (allowRetry, pCrdType) of each entry in downReqs.
    val downReqRetry = scala.collection.mutable.ArrayBuffer.empty[(Boolean, BigInt)]
    var upSnps = 0
    // Upstream CompData DBID per TxnID, and every upstream Snoop as (opcode, txnID, addr).
    val upDatDbid = scala.collection.mutable.Map.empty[BigInt, BigInt]
    val upDatResp = scala.collection.mutable.Map.empty[BigInt, BigInt]
    val upSnpLog = scala.collection.mutable.ArrayBuffer.empty[(BigInt, BigInt, BigInt)]

    dut.io.l2NodeId.poke(1.U)
    dut.io.homeNodeId.poke(home.U)
    dut.io.flush.poke(false.B)
    dut.io.vaddr.poke(0.U)
    dut.io.directorySet.poke(0.U)
    dut.io.directoryWay.poke(0.U)
    dut.io.req.valid.poke(false.B)
    dut.io.evt.valid.poke(false.B)
    dut.io.prefetchTask.valid.poke(false.B)
    dut.io.upRspIn.valid.poke(false.B)
    dut.io.upDatIn.valid.poke(false.B)
    dut.io.downRsp.valid.poke(false.B)
    dut.io.downDat.valid.poke(false.B)
    dut.io.downSnp.valid.poke(false.B)
    dut.io.upRsp.ready.poke(true.B)
    dut.io.upDat.ready.poke(true.B)
    dut.io.upSnp.ready.poke(true.B)
    dut.io.downReq.ready.poke(true.B)
    dut.io.downTxRsp.ready.poke(true.B)
    dut.io.downTxDat.ready.poke(true.B)

    private def fire(v: Bool, r: Bool): Boolean = v.peek().litToBoolean && r.peek().litToBoolean

    def tick(): Unit = {
      val q = dut.io.downReq
      if (fire(q.valid, q.ready))
        downReqs += DReq(q.bits.opcode.peek().litValue, q.bits.addr.peek().litValue,
          q.bits.txnID.peek().litValue, q.bits.srcID.peek().litValue, q.bits.tgtID.peek().litValue,
          q.bits.order.peek().litValue, q.bits.expCompAck.peek().litToBoolean)
      if (fire(q.valid, q.ready))
        downReqRetry += ((q.bits.allowRetry.peek().litToBoolean, q.bits.pCrdType.peek().litValue))
      val td = dut.io.downTxDat
      if (fire(td.valid, td.ready)) {
        td.bits.srcID.expect(1.U)
        td.bits.poison.expect(0.U)
        downDats += DDat(td.bits.opcode.peek().litValue, td.bits.txnID.peek().litValue,
          td.bits.tgtID.peek().litValue, td.bits.dataID.peek().litValue.toInt,
          td.bits.data.peek().litValue, td.bits.resp.peek().litValue,
          td.bits.fwdState.peek().litValue, td.bits.dbID.peek().litValue,
          td.bits.homeNID.peek().litValue)
      }
      val tr = dut.io.downTxRsp
      if (fire(tr.valid, tr.ready)) {
        tr.bits.srcID.expect(1.U)
        downRsps += DRsp(tr.bits.opcode.peek().litValue, tr.bits.txnID.peek().litValue,
          tr.bits.tgtID.peek().litValue, tr.bits.resp.peek().litValue, tr.bits.fwdState.peek().litValue)
      }
      val ud = dut.io.upDat
      if (fire(ud.valid, ud.ready)) {
        ud.bits.opcode.expect(CompactChiOpcode.Dat.CompData)
        upDats += UDat(ud.bits.txnID.peek().litValue, ud.bits.tgtID.peek().litValue,
          ud.bits.dataID.peek().litValue.toInt, ud.bits.data.peek().litValue, ud.bits.respErr.peek().litValue)
        upDatDbid(ud.bits.txnID.peek().litValue) = ud.bits.dbID.peek().litValue
        upDatResp(ud.bits.txnID.peek().litValue) = ud.bits.resp.peek().litValue
      }
      val ur = dut.io.upRsp
      if (fire(ur.valid, ur.ready))
        upRsps += URsp(ur.bits.opcode.peek().litValue, ur.bits.txnID.peek().litValue,
          ur.bits.tgtID.peek().litValue, ur.bits.dbID.peek().litValue, ur.bits.respErr.peek().litValue)
      if (fire(dut.io.upSnp.valid, dut.io.upSnp.ready)) {
        upSnps += 1
        upSnpLog += ((dut.io.upSnp.bits.opcode.peek().litValue, dut.io.upSnp.bits.txnID.peek().litValue,
          dut.io.upSnp.bits.addr.peek().litValue))
      }
      dut.clock.step()
    }

    def until(what: String, limit: Int = 300)(cond: => Boolean): Unit = {
      var cycles = 0
      while (!cond && cycles < limit) { tick(); cycles += 1 }
      withClue(s"$what: no progress after $cycles cycles; downReqs=$downReqs downDats=$downDats " +
        s"downRsps=$downRsps upDats=$upDats upRsps=$upRsps: ") { cond shouldBe true }
    }

    def idle(): Unit = {
      until("MSHRs retire")(dut.io.resources.mshrs.peek().litValue == 0)
      for (_ <- 0 until 4) tick()
    }

    def issue(addr: BigInt, txn: Int, opcode: UInt, order: Int = 0, size: Int = 6,
              expData: Option[Boolean] = None, expStash: Boolean = false): Unit = {
      val r = dut.io.req.bits
      r.opcode.poke(opcode)
      r.addr.poke(addr.U)
      r.size.poke(size.U)
      r.srcID.poke(2.U)
      r.tgtID.poke(1.U)
      r.txnID.poke(txn.U)
      r.order.poke(order.U)
      r.excl.poke(false.B)
      r.expCompData.poke(expData.getOrElse(opcode.litValue == CompactChiOpcode.Req.ReadOnce.litValue).B)
      r.expCompStash.poke(expStash.B)
      r.wayValid.poke(false.B)
      r.traceTag.poke(false.B)
      dut.io.req.valid.poke(true.B)
      until(s"req txn $txn ready")(dut.io.req.ready.peek().litToBoolean)
      tick()
      dut.io.req.valid.poke(false.B)
    }

    /** Two downstream DAT beats (DataID 0/2) for downstream TxnID `txn`. */
    def downData(txn: BigInt, opcode: UInt, words: Seq[BigInt], resp: Int, dbid: Int,
                 src: Int = home, homeNid: Int = home, respErr: Int = 0, poison: Int = 0): Unit =
      for (beat <- 0 until 2) downBeat(txn, opcode, beat, words(beat), resp, dbid, src, homeNid, respErr, poison)

    def downBeat(txn: BigInt, opcode: UInt, beat: Int, word: BigInt, resp: Int, dbid: Int,
                 src: Int = home, homeNid: Int = home, respErr: Int = 0, poison: Int = 0): Unit = {
      val b = dut.io.downDat.bits
      locally {
        b.opcode.poke(opcode)
        b.txnID.poke(txn.U)
        b.srcID.poke(src.U)
        b.tgtID.poke(1.U)
        b.homeNID.poke(homeNid.U)
        b.dbID.poke(dbid.U)
        b.resp.poke(resp.U)
        b.respErr.poke(respErr.U)
        b.traceTag.poke(false.B)
        b.dataID.poke((beat * 2).U)
        b.data.poke(word.U)
        b.dataCheck.poke(ChiTestIntegrity.oddParity(word).U)
        b.poison.poke(poison.U)
        dut.io.downDat.valid.poke(true.B)
        until(s"downDat txn $txn beat $beat ready")(dut.io.downDat.ready.peek().litToBoolean)
        tick()
        dut.io.downDat.valid.poke(false.B)
      }
    }

    def response(txn: BigInt, opcode: UInt, dbid: Int = 0, src: Int = home, kind: Int = 0,
                 resp: Int = 0): Unit = {
      val b = dut.io.downRsp.bits
      b.opcode.poke(opcode)
      b.txnID.poke(txn.U)
      b.srcID.poke(src.U)
      b.tgtID.poke(1.U)
      b.dbID.poke(dbid.U)
      b.respErr.poke(0.U)
      b.resp.poke(resp.U)
      b.pCrdType.poke(kind.U)
      b.cBusy.poke(0.U)
      b.traceTag.poke(false.B)
      dut.io.downRsp.valid.poke(true.B)
      until(s"downRsp txn $txn ready")(dut.io.downRsp.ready.peek().litToBoolean)
      tick()
      dut.io.downRsp.valid.poke(false.B)
    }

    /** ReadOnce miss to `addr`: ReadNotSharedDirty, CompData, then the refill CompAck.
      * resp 1 = SC, 2 = UC, 6 = UD_PD. Returns the downstream read. */
    def acquire(addr: BigInt, txn: Int, words: Seq[BigInt], resp: Int,
                homeNid: Int = home): DReq = {
      val before = downReqs.size
      issue(addr, txn, CompactChiOpcode.Req.ReadOnce)
      until(s"ReadNotSharedDirty for txn $txn")(downReqs.size > before)
      val read = downReqs(before)
      read.op shouldBe DownstreamOpcode.ReadNotSharedDirty.litValue
      read.addr shouldBe addr
      downSlice(read.txn) shouldBe ((addr >> 6) & 3).toInt
      downData(read.txn, DownstreamDataOpcode.CompData, words, resp, dbid = 40 + txn, homeNid = homeNid)
      until(s"refill CompAck for txn $txn")(downRsps.exists(r =>
        r.op == DownstreamResponseOpcode.CompAck.litValue && r.txn == 40 + txn))
      read
    }

    def readDone(txn: Int, words: Seq[BigInt]): Unit = {
      until(s"upstream CompData txn $txn")(upDats.count(_.txn == txn) == 2)
      val beats = upDats.filter(_.txn == txn)
      beats.map(_.id).toSeq shouldBe Seq(0, 1)
      beats.map(_.data).toSeq shouldBe words
      beats.foreach(_.tgt shouldBe 2)
    }

    /** Home Snoop on the downstream SNP channel. */
    private def setHomeSnoop(opcode: UInt, addr: BigInt, txn: Int): Unit = {
      val b = dut.io.downSnp.bits
      b.opcode.poke(opcode)
      b.addr.poke((addr >> 3).U)
      b.txnID.poke(txn.U)
      b.srcID.poke(home.U)
      b.fwdNID.poke(0.U)
      b.fwdTxnID.poke(0.U)
      b.retToSrc.poke(false.B)
      b.ns.poke(false.B)
      b.traceTag.poke(false.B)
    }
    def homeSnoopValid(opcode: UInt, addr: BigInt, txn: Int): Unit = {
      setHomeSnoop(opcode, addr, txn)
      dut.io.downSnp.valid.poke(true.B)
    }
    def homeSnoopBlocked(opcode: UInt, addr: BigInt, txn: Int, cycles: Int): Unit = {
      setHomeSnoop(opcode, addr, txn)
      dut.io.downSnp.valid.poke(true.B)
      until(s"Snoop $txn accepted")(dut.io.downSnp.ready.peek().litToBoolean)
      tick()
      dut.io.downSnp.valid.poke(false.B)
      for (_ <- 0 until cycles) {
        withClue(s"Snoop response $txn must wait for CompDBIDResp") {
          dut.io.downTxRsp.valid.expect(false.B)
          dut.io.downTxDat.valid.expect(false.B)
        }
        tick()
      }
    }
    def homeSnoop(opcode: UInt, addr: BigInt, txn: Int): Unit = {
      setHomeSnoop(opcode, addr, txn)
      dut.io.downSnp.valid.poke(true.B)
      until(s"Snoop $txn ready")(dut.io.downSnp.ready.peek().litToBoolean)
      tick()
      dut.io.downSnp.valid.poke(false.B)
    }

    /** Core EVT (Evict / WriteBackFull) from Core node 2. */
    def evt(addr: BigInt, txn: Int, opcode: UInt): Unit = {
      val e = dut.io.evt.bits
      e.opcode.poke(opcode)
      e.addr.poke(addr.U)
      e.srcID.poke(2.U)
      e.tgtID.poke(1.U)
      e.txnID.poke(txn.U)
      e.ns.poke(false.B)
      e.memAttr.poke(false.B)
      e.wayValid.poke(false.B)
      e.way.poke(0.U)
      e.traceTag.poke(false.B)
      dut.io.evt.valid.poke(true.B)
      until(s"evt txn $txn ready")(dut.io.evt.ready.peek().litToBoolean)
      tick()
      dut.io.evt.valid.poke(false.B)
    }

    /** Core CompAck / SnpResp with TxnID = an L2 DBID or Snoop TxnID. */
    def coreRsp(opcode: UInt, txn: BigInt, resp: Int = 0): Unit = {
      val r = dut.io.upRspIn.bits
      r.opcode.poke(opcode)
      r.txnID.poke(txn.U)
      r.srcID.poke(2.U)
      r.tgtID.poke(1.U)
      r.respErr.poke(0.U)
      r.resp.poke(resp.U)
      r.traceTag.poke(false.B)
      dut.io.upRspIn.valid.poke(true.B)
      until(s"Core RSP $txn ready")(dut.io.upRspIn.ready.peek().litToBoolean)
      tick()
      dut.io.upRspIn.valid.poke(false.B)
    }

    /** Two Core DAT beats (DataID 0/1) with TxnID = an L2 DBID or Snoop TxnID. */
    def coreData(opcode: UInt, txn: BigInt, words: Seq[BigInt], resp: Int): Unit =
      for (beat <- 0 until 2) {
        val b = dut.io.upDatIn.bits
        b.opcode.poke(opcode)
        b.txnID.poke(txn.U)
        b.srcID.poke(2.U)
        b.tgtID.poke(1.U)
        b.respErr.poke(0.U)
        b.resp.poke(resp.U)
        b.dataID.poke(beat.U)
        b.data.poke(words(beat).U)
        b.byteEnable.poke(((BigInt(1) << b.byteEnable.getWidth) - 1).U)
        b.traceTag.poke(false.B)
        dut.io.upDatIn.valid.poke(true.B)
        until(s"Core DAT $txn beat $beat ready")(dut.io.upDatIn.ready.peek().litToBoolean)
        tick()
        dut.io.upDatIn.valid.poke(false.B)
      }

    /** ReadOnce hit: data returns without any new downstream request. */
    def hit(addr: BigInt, txn: Int, words: Seq[BigInt]): Unit = {
      val before = downReqs.size
      issue(addr, txn, CompactChiOpcode.Req.ReadOnce)
      readDone(txn, words)
      idle()
      downReqs.size shouldBe before
    }
  }

  private def runTop(d: ChiParams = ChiParams())(body: (L2Cache, Top) => Unit): Unit =
    test(new L2Cache(CompactChiParams(tagAliasBits = 1), d, tp)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      val t = new Top(dut)
      for (_ <- 0 until 3) t.tick()
      body(dut, t)
    }

  it should "clean a dirty line with CleanShared, then drop it with CleanInvalid" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (_, t) =>
      val addr = BigInt(0x1040) // Slice 1
      val words = Seq(BigInt(0xabcdef), (BigInt(1) << 248) + 0x12345)
      t.acquire(addr, 1, words, resp = 6)
      t.readDone(1, words)
      t.idle()

      // CleanShared on UD: WriteCleanFull + CopyBackWrData, then downstream CleanShared.
      t.issue(addr, 3, CompactChiOpcode.Req.CleanShared)
      t.until("WriteCleanFull")(t.downReqs.exists(_.op == DownstreamOpcode.WriteCleanFull.litValue))
      val wcf = t.downReqs.find(_.op == DownstreamOpcode.WriteCleanFull.litValue).get
      wcf.addr shouldBe addr
      wcf.tgt shouldBe home
      downSlice(wcf.txn) shouldBe 1
      for (_ <- 0 until 4) t.tick()
      t.downDats shouldBe empty // no data before CompDBIDResp
      t.upRsps shouldBe empty
      t.response(wcf.txn, DownstreamResponseOpcode.CompDBIDResp, dbid = 81)
      t.until("WriteCleanFull data")(t.downDats.count(_.txn == 81) == 2)
      val wb = t.downDats.filter(_.txn == 81)
      wb.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.CopyBackWrData.litValue)
      wb.map(_.id) shouldBe Seq(0, 2)
      wb.map(_.data) shouldBe words
      wb.map(_.resp).distinct shouldBe Seq(BigInt(6)) // UD_PD
      wb.map(_.tgt).distinct shouldBe Seq(BigInt(home))
      t.until("downstream CleanShared")(t.downReqs.exists(_.op == DownstreamOpcode.CleanShared.litValue))
      val cs = t.downReqs.find(_.op == DownstreamOpcode.CleanShared.litValue).get
      cs.addr shouldBe addr
      t.upRsps shouldBe empty // CompCMO waits for the downstream Comp
      t.response(cs.txn, DownstreamResponseOpcode.Comp)
      t.until("CompCMO for CleanShared")(t.upRsps.exists(_.txn == 3))
      t.upRsps.last shouldBe URsp(CompactChiOpcode.Rsp.CompCMO.litValue, 3, 2, t.upRsps.last.dbID, 0)
      t.idle()
      t.hit(addr, 4, words) // CleanShared keeps the (now clean) line

      // CleanInvalid on a clean line: Evict without data or victim CompAck, then CleanInvalid.
      val dataBefore = t.downDats.size
      val reqBefore = t.downReqs.size
      t.issue(addr, 5, CompactChiOpcode.Req.CleanInvalid)
      t.until("Evict")(t.downReqs.drop(reqBefore).exists(_.op == DownstreamOpcode.Evict.litValue))
      val evict = t.downReqs.drop(reqBefore).find(_.op == DownstreamOpcode.Evict.litValue).get
      evict.addr shouldBe addr
      evict.expCompAck shouldBe false
      t.response(evict.txn, DownstreamResponseOpcode.Comp, dbid = 82)
      t.until("downstream CleanInvalid")(t.downReqs.drop(reqBefore).exists(_.op == DownstreamOpcode.CleanInvalid.litValue))
      val ci = t.downReqs.drop(reqBefore).find(_.op == DownstreamOpcode.CleanInvalid.litValue).get
      ci.addr shouldBe addr
      t.response(ci.txn, DownstreamResponseOpcode.Comp)
      t.until("CompCMO for CleanInvalid")(t.upRsps.exists(_.txn == 5))
      t.upRsps.last.op shouldBe CompactChiOpcode.Rsp.CompCMO.litValue
      t.upRsps.last.tgt shouldBe 2
      t.idle()
      t.downDats.size shouldBe dataBefore
      t.downRsps.exists(_.txn == 82) shouldBe false

      // Invalidation shows up as a real miss.
      t.acquire(addr, 6, words, resp = 1)
      t.readDone(6, words)
      t.upSnps shouldBe 0
    }
  }

  it should "write back a dirty victim with WriteBackFull before refilling its way" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (_, t) =>
      // Slice 2, set 0: three tags for a two-way set.
      val addrs = Seq(0x1080, 0x1280, 0x1480).map(BigInt(_))
      val words = addrs.indices.map(i => Seq(BigInt(0x3100 + i), (BigInt(1) << 240) + 0x77 + i))
      for (i <- 0 until 2) {
        t.acquire(addrs(i), 1 + i, words(i), resp = 6) // UD_PD
        t.readDone(1 + i, words(i))
        t.idle()
      }

      val reqBefore = t.downReqs.size
      t.issue(addrs(2), 3, CompactChiOpcode.Req.ReadOnce)
      t.until("refill read")(t.downReqs.size > reqBefore)
      val read = t.downReqs(reqBefore)
      read.op shouldBe DownstreamOpcode.ReadNotSharedDirty.litValue
      read.addr shouldBe addrs(2)
      downSlice(read.txn) shouldBe 2
      t.downData(read.txn, DownstreamDataOpcode.CompData, words(2), resp = 1, dbid = 43)

      // Equal RRPVs evict way 0, i.e. the first fill.
      t.until("WriteBackFull")(t.downReqs.exists(_.op == DownstreamOpcode.WriteBackFull.litValue))
      val wbf = t.downReqs.find(_.op == DownstreamOpcode.WriteBackFull.litValue).get
      wbf.addr shouldBe addrs(0)
      wbf.tgt shouldBe home
      wbf.expCompAck shouldBe false
      downSlice(wbf.txn) shouldBe 2
      for (_ <- 0 until 4) t.tick()
      t.downDats shouldBe empty        // CopyBackWrData waits for the DBID
      t.upDats.count(_.txn == 3) shouldBe 0 // the refill waits for the victim

      t.response(wbf.txn, DownstreamResponseOpcode.CompDBIDResp, dbid = 73)
      t.until("victim data")(t.downDats.count(_.txn == 73) == 2)
      val wb = t.downDats.filter(_.txn == 73)
      wb.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.CopyBackWrData.litValue)
      wb.map(_.id) shouldBe Seq(0, 2)
      wb.map(_.data) shouldBe words(0)
      wb.map(_.resp).distinct shouldBe Seq(BigInt(6)) // UD_PD
      wb.map(_.tgt).distinct shouldBe Seq(BigInt(home))
      t.readDone(3, words(2))
      t.idle()
      // A CompDBIDResp WriteBackFull needs no victim CompAck.
      t.downRsps.exists(_.txn == 73) shouldBe false
      t.downReqs.count(_.op == DownstreamOpcode.WriteBackFull.litValue) shouldBe 1

      // The surviving way and the new line both hit.
      t.hit(addrs(1), 4, words(1))
      t.hit(addrs(2), 5, words(2))
      t.upSnps shouldBe 0
    }
  }

  it should "address refill CompAck by HomeNID/DBID and answer forwarded Snoops with DCT" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (dut, t) =>
      // (a) CompAck goes to CompData.HomeNID with TxnID = CompData.DBID, not to homeNodeId.
      val clean = BigInt(0x10c0) // Slice 3, refilled SC
      val dirty = BigInt(0x1000) // Slice 0, refilled UD_PD
      val cw = Seq(BigInt(0x5150), BigInt(0x5151))
      val dw = Seq(BigInt(0xd0d0), (BigInt(1) << 200) + 0xd1)
      t.acquire(clean, 1, cw, resp = 1, homeNid = 12)
      t.readDone(1, cw)
      t.idle()
      t.downRsps.filter(_.op == DownstreamResponseOpcode.CompAck.litValue) shouldBe
        Seq(DRsp(DownstreamResponseOpcode.CompAck.litValue, 41, 12, 0, 0))
      t.acquire(dirty, 2, dw, resp = 6)
      t.readDone(2, dw)
      t.idle()
      t.downRsps.filter(_.op == DownstreamResponseOpcode.CompAck.litValue).last shouldBe
        DRsp(DownstreamResponseOpcode.CompAck.litValue, 42, home, 0, 0)

      def snoop(addr: BigInt, txn: Int, fwdTxn: Int): Unit = {
        val s = dut.io.downSnp.bits
        s.opcode.poke(DownstreamSnoopOpcode.SnpSharedFwd)
        s.addr.poke((addr >> 3).U)
        s.txnID.poke(txn.U)
        s.srcID.poke(home.U)
        s.fwdNID.poke(30.U)
        s.fwdTxnID.poke(fwdTxn.U)
        s.retToSrc.poke(false.B)
        s.ns.poke(false.B)
        s.traceTag.poke(false.B)
        dut.io.downSnp.valid.poke(true.B)
        t.until(s"Snoop $txn ready")(dut.io.downSnp.ready.peek().litToBoolean)
        t.tick()
        dut.io.downSnp.valid.poke(false.B)
      }
      def dct(fwdTxn: Int, snpTxn: Int, words: Seq[BigInt]): Unit = {
        t.until(s"DCT CompData $fwdTxn")(t.downDats.count(_.txn == fwdTxn) == 2)
        val beats = t.downDats.filter(_.txn == fwdTxn)
        beats.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.CompData.litValue)
        beats.map(_.tgt).distinct shouldBe Seq(BigInt(30))     // FwdNID
        beats.map(_.homeNID).distinct shouldBe Seq(BigInt(home)) // Snoop SrcID
        beats.map(_.dbID).distinct shouldBe Seq(BigInt(snpTxn))  // Snoop TxnID
        beats.map(_.resp).distinct shouldBe Seq(BigInt(1))       // SC forwarded
        beats.map(_.id) shouldBe Seq(0, 2)
        beats.map(_.data) shouldBe words
      }

      // (b) SC line: no data back to Home, SnpRespFwded on TXRSP plus DCT.
      snoop(clean, 300, 60)
      t.until("SnpRespFwded")(t.downRsps.exists(_.txn == 300))
      t.downRsps.find(_.txn == 300).get shouldBe
        DRsp(DownstreamResponseOpcode.SnpRespFwded.litValue, 300, home, 1, 1) // SC, FwdState SC
      dct(60, 300, cw)
      t.idle()
      t.downDats.exists(_.txn == 300) shouldBe false

      // (c) UD line: SnpRespDataFwded passes the dirty data to Home and DCT forwards SC.
      snoop(dirty, 301, 61)
      t.until("SnpRespDataFwded")(t.downDats.count(_.txn == 301) == 2)
      val back = t.downDats.filter(_.txn == 301)
      back.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.SnpRespDataFwded.litValue)
      back.map(_.tgt).distinct shouldBe Seq(BigInt(home))
      back.map(_.resp).distinct shouldBe Seq(BigInt(5)) // SC_PD
      back.map(_.fwdState).distinct shouldBe Seq(BigInt(1))
      back.map(_.id) shouldBe Seq(0, 2)
      back.map(_.data) shouldBe dw
      dct(61, 301, dw)
      t.idle()
      t.downRsps.exists(_.txn == 301) shouldBe false

      // Both lines stay valid as SC.
      t.hit(clean, 3, cw)
      t.hit(dirty, 4, dw)
      t.upSnps shouldBe 0
    }
  }

  it should "order MMIO by ReadReceipt and DBIDRespOrd and target SAM-selected Homes" taggedAs(FocusedTest, SlowTest) in {
    val homeA = 20
    val homeB = 21
    val d = ChiParams(sam = Seq(
      SamEntry(base = BigInt("80000000", 16), mask = BigInt("0fffffff", 16), nodeId = homeA),
      SamEntry(base = BigInt("90000000", 16), mask = BigInt("0fffffff", 16), nodeId = homeB)))
    runTop(d) { (dut, t) =>
      val mmioTxn = (entry: Int) => (BigInt(1) << (d.txnIdBits - 1)) | entry
      val ra = BigInt("80000000", 16)
      val rb = BigInt("90000040", 16)
      val wd = BigInt("a0000000", 16) // no SAM row: homeNodeId
      val aw = Seq(BigInt(0xa0a0), BigInt(0xa1a1))
      val bw = Seq(BigInt(0xb0b0), BigInt(0xb1b1))

      // Ordered ReadNoSnp to Home A.
      t.issue(ra, 10, CompactChiOpcode.Req.ReadNoSnp, order = 2)
      t.until("ordered ReadNoSnp")(t.downReqs.nonEmpty)
      t.downReqs.head shouldBe DReq(DownstreamOpcode.ReadNoSnp.litValue, ra, mmioTxn(0), 1, homeA, 2, false)

      // An unordered ReadNoSnp to Home B is held while A awaits its ReadReceipt.
      t.issue(rb, 11, CompactChiOpcode.Req.ReadNoSnp)
      t.downBeat(mmioTxn(0), DownstreamDataOpcode.CompData, 0, aw(0), resp = 0, dbid = 0, src = homeA)
      for (_ <- 0 until 8) {
        dut.io.upDat.valid.expect(false.B) // no data before ReadReceipt
        dut.io.downDat.ready.expect(false.B) // beat 0 still held
        t.tick()
      }
      t.downReqs.size shouldBe 1

      t.response(mmioTxn(0), DownstreamResponseOpcode.ReadReceipt, src = homeA)
      t.until("held ReadNoSnp released")(t.downReqs.size == 2)
      t.downReqs(1) shouldBe DReq(DownstreamOpcode.ReadNoSnp.litValue, rb, mmioTxn(1), 1, homeB, 0, false)
      t.downBeat(mmioTxn(0), DownstreamDataOpcode.CompData, 1, aw(1), resp = 0, dbid = 0, src = homeA)
      t.until("ordered read data")(t.upDats.count(_.txn == 10) == 2)
      t.upDats.filter(_.txn == 10) shouldBe Seq(UDat(10, 2, 0, aw(0), 0), UDat(10, 2, 1, aw(1), 0))

      // The unordered read needs no ReadReceipt.
      t.downData(mmioTxn(1), DownstreamDataOpcode.CompData, bw, resp = 0, dbid = 0, src = homeB)
      t.until("unordered read data")(t.upDats.count(_.txn == 11) == 2)
      t.upDats.filter(_.txn == 11) shouldBe Seq(UDat(11, 2, 0, bw(0), 0), UDat(11, 2, 1, bw(1), 0))
      for (_ <- 0 until 4) t.tick()
      t.upRsps shouldBe empty // reads complete with CompData only

      // Ordered WriteNoSnpFull to the default Home, completed with DBIDRespOrd + Comp.
      val ww = Seq(BigInt(0xc0c0), BigInt(0xc1c1))
      t.issue(wd, 12, CompactChiOpcode.Req.WriteNoSnpFull, order = 2)
      t.until("upstream DBIDResp")(t.upRsps.nonEmpty)
      val dbid = t.upRsps.head
      dbid.op shouldBe CompactChiOpcode.Rsp.DBIDResp.litValue
      dbid.txn shouldBe 12
      dbid.tgt shouldBe 2
      for (beat <- 0 until 2) {
        val u = dut.io.upDatIn.bits
        u.opcode.poke(CompactChiOpcode.Dat.NonCopyBackWrData)
        u.txnID.poke(dbid.dbID.U)
        u.srcID.poke(2.U)
        u.tgtID.poke(1.U)
        u.respErr.poke(0.U)
        u.resp.poke(0.U)
        u.dataID.poke(beat.U)
        u.data.poke(ww(beat).U)
        u.byteEnable.poke(((BigInt(1) << 32) - 1).U)
        u.traceTag.poke(false.B)
        dut.io.upDatIn.valid.poke(true.B)
        t.until(s"write data beat $beat")(dut.io.upDatIn.ready.peek().litToBoolean)
        t.tick()
        dut.io.upDatIn.valid.poke(false.B)
      }
      t.until("WriteNoSnpFull")(t.downReqs.size == 3)
      val w = t.downReqs(2)
      w.op shouldBe DownstreamOpcode.WriteNoSnpFull.litValue
      (w.addr, w.src, w.tgt, w.order) shouldBe ((wd, BigInt(1), BigInt(home), BigInt(2)))
      for (_ <- 0 until 4) t.tick()
      t.downDats shouldBe empty

      t.response(w.txn, DownstreamResponseOpcode.DBIDRespOrd, dbid = 77)
      t.until("write data downstream")(t.downDats.count(_.txn == 77) == 2)
      val wdat = t.downDats.filter(_.txn == 77)
      wdat.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.NonCopyBackWrData.litValue)
      wdat.map(_.tgt).distinct shouldBe Seq(BigInt(home))
      wdat.map(_.id) shouldBe Seq(0, 2)
      wdat.map(_.data) shouldBe ww
      for (_ <- 0 until 4) t.tick()
      t.upRsps.size shouldBe 1 // upstream Comp waits for the downstream Comp
      t.response(w.txn, DownstreamResponseOpcode.Comp)
      t.until("upstream Comp")(t.upRsps.size == 2)
      t.upRsps(1).op shouldBe CompactChiOpcode.Rsp.Comp.litValue
      (t.upRsps(1).txn, t.upRsps(1).tgt, t.upRsps(1).respErr) shouldBe ((BigInt(12), BigInt(2), BigInt(0)))
      for (_ <- 0 until 8) t.tick()
      t.downReqs.size shouldBe 3
      t.upSnps shouldBe 0
    }
  }

  it should "route RetryAck/PCrdGrant across Slices, hold early credits and retry a dirty victim" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (dut, t) =>
      val a = BigInt(0x1040) // Slice 1
      val b = BigInt(0x1080) // Slice 2
      val aw = Seq(BigInt(0xa1), BigInt(0xa2))
      val bw = Seq(BigInt(0xb1), BigInt(0xb2))
      t.issue(a, 1, CompactChiOpcode.Req.ReadOnce)
      t.until("read A")(t.downReqs.size == 1)
      t.issue(b, 2, CompactChiOpcode.Req.ReadOnce)
      t.until("read B")(t.downReqs.size == 2)
      val (ra, rb) = (t.downReqs(0), t.downReqs(1))
      (downSlice(ra.txn), downSlice(rb.txn)) shouldBe ((1, 2))
      t.downReqRetry.take(2) shouldBe Seq((true, BigInt(0)), (true, BigInt(0)))

      // A credit that arrives before any RetryAck is held, not lost and not used.
      t.response(0xfff, DownstreamResponseOpcode.PCrdGrant, kind = 3)
      dut.io.resources.credits.expect(1.U)
      t.response(rb.txn, DownstreamResponseOpcode.RetryAck, kind = 3)
      t.response(ra.txn, DownstreamResponseOpcode.RetryAck, kind = 5)
      // B matches the held credit; A (type 5) keeps waiting.
      t.until("B reissue")(t.downReqs.size == 3)
      t.downReqs(2) shouldBe rb
      t.downReqRetry(2) shouldBe ((false, BigInt(3)))
      for (_ <- 0 until 10) t.tick()
      t.downReqs.size shouldBe 3
      dut.io.resources.retryOwners.expect(1.U)
      dut.io.resources.credits.expect(0.U)
      // A credit from another Home matches no owner.
      t.response(0xfff, DownstreamResponseOpcode.PCrdGrant, src = 9, kind = 5)
      for (_ <- 0 until 10) t.tick()
      t.downReqs.size shouldBe 3
      t.response(0xfff, DownstreamResponseOpcode.PCrdGrant, kind = 5)
      t.until("A reissue")(t.downReqs.size == 4)
      t.downReqs(3) shouldBe ra
      t.downReqRetry(3) shouldBe ((false, BigInt(5)))
      dut.io.resources.retryOwners.expect(0.U)
      dut.io.resources.credits.expect(1.U) // the Home 9 credit stays unmatched

      t.downData(rb.txn, DownstreamDataOpcode.CompData, bw, resp = 1, dbid = 42)
      t.downData(ra.txn, DownstreamDataOpcode.CompData, aw, resp = 1, dbid = 41)
      t.readDone(1, aw)
      t.readDone(2, bw)
      t.idle()

      // Dirty victim WriteBackFull retried with its credit, then completed.
      val v = Seq(0x10c0, 0x12c0, 0x14c0).map(BigInt(_)) // Slice 3, set 0
      val vw = v.indices.map(i => Seq(BigInt(0xc10 + i), BigInt(0xc20 + i)))
      for (i <- 0 until 2) {
        t.acquire(v(i), 3 + i, vw(i), resp = 6)
        t.readDone(3 + i, vw(i))
        t.idle()
      }
      val before = t.downReqs.size
      t.issue(v(2), 5, CompactChiOpcode.Req.ReadOnce)
      t.until("refill read")(t.downReqs.size > before)
      t.downData(t.downReqs(before).txn, DownstreamDataOpcode.CompData, vw(2), resp = 1, dbid = 45)
      t.until("WriteBackFull")(t.downReqs.drop(before).exists(_.op == DownstreamOpcode.WriteBackFull.litValue))
      val wi = t.downReqs.indexWhere(_.op == DownstreamOpcode.WriteBackFull.litValue)
      val wbf = t.downReqs(wi)
      t.downReqRetry(wi) shouldBe ((true, BigInt(0)))
      t.response(wbf.txn, DownstreamResponseOpcode.RetryAck, kind = 7)
      for (_ <- 0 until 6) t.tick()
      t.downDats shouldBe empty
      t.response(0xfff, DownstreamResponseOpcode.PCrdGrant, kind = 7)
      t.until("WriteBackFull reissue")(t.downReqs.size == wi + 2)
      t.downReqs(wi + 1) shouldBe wbf
      t.downReqRetry(wi + 1) shouldBe ((false, BigInt(7)))
      t.response(wbf.txn, DownstreamResponseOpcode.CompDBIDResp, dbid = 75)
      t.until("victim data")(t.downDats.count(_.txn == 75) == 2)
      t.downDats.filter(_.txn == 75).map(_.data) shouldBe vw(0)
      t.readDone(5, vw(2))
      t.idle()
      dut.io.resources.retryOwners.expect(0.U)
      dut.io.resources.credits.expect(1.U)
    }
  }

  it should "evict clean victims with WriteEvictOrEvict via Comp+CompAck or CompDBIDResp+data" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (_, t) =>
      val addrs = Seq(0x1040, 0x1240, 0x1440, 0x1640).map(BigInt(_)) // Slice 1, set 0
      val words = addrs.indices.map(i => Seq(BigInt(0xe10 + i), (BigInt(1) << 230) + i))
      t.acquire(addrs(0), 1, words(0), resp = 1) // SC
      t.readDone(1, words(0)); t.idle()
      // CompData_UC also installs SC (MSHRCtl keeps only the dirty bit), so both are SC.
      t.acquire(addrs(1), 2, words(1), resp = 1)
      t.readDone(2, words(1)); t.idle()

      def replace(addr: BigInt, txn: Int, w: Seq[BigInt], victims: Set[BigInt]): DReq = {
        val before = t.downReqs.size
        t.issue(addr, txn, CompactChiOpcode.Req.ReadOnce)
        t.until(s"refill read $txn")(t.downReqs.size > before)
        t.downData(t.downReqs(before).txn, DownstreamDataOpcode.CompData, w, resp = 1, dbid = 40 + txn)
        t.until(s"WriteEvictOrEvict $txn")(t.downReqs.drop(before).exists(_.op == DownstreamOpcode.WriteEvictOrEvict.litValue))
        val weoe = t.downReqs.drop(before).find(_.op == DownstreamOpcode.WriteEvictOrEvict.litValue).get
        victims should contain (weoe.addr)
        weoe.expCompAck shouldBe true
        weoe.tgt shouldBe home
        downSlice(weoe.txn) shouldBe 1
        for (_ <- 0 until 4) t.tick()
        t.upDats.count(_.txn == txn) shouldBe 0
        weoe
      }

      // SC victim, Home answers Comp: a victim CompAck to DBID, no data.
      val first = replace(addrs(2), 3, words(2), Set(addrs(0)))
      val dataBefore = t.downDats.size
      t.response(first.txn, DownstreamResponseOpcode.Comp, dbid = 71)
      t.until("victim CompAck")(t.downRsps.exists(_.txn == 71))
      t.downRsps.find(_.txn == 71).get shouldBe DRsp(DownstreamResponseOpcode.CompAck.litValue, 71, home, 0, 0)
      t.readDone(3, words(2)); t.idle()
      t.downDats.size shouldBe dataBefore

      // SC victim, Home answers CompDBIDResp: clean CopyBackWrData, no CompAck.
      val second = replace(addrs(3), 4, words(3), Set(addrs(1)))
      t.response(second.txn, DownstreamResponseOpcode.CompDBIDResp, dbid = 72)
      t.until("victim data")(t.downDats.count(_.txn == 72) == 2)
      val wb = t.downDats.filter(_.txn == 72)
      wb.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.CopyBackWrData.litValue)
      wb.map(_.resp).distinct shouldBe Seq(BigInt(1)) // SC
      wb.map(_.id) shouldBe Seq(0, 2)
      wb.map(_.data) shouldBe words(1)
      t.readDone(4, words(3)); t.idle()
      t.downRsps.exists(_.txn == 72) shouldBe false

      t.hit(addrs(2), 5, words(2))
      t.hit(addrs(3), 6, words(3))
      // The first victim is gone: its read misses and replaces one of the new lines.
      val third = replace(addrs(0), 7, words(0), Set(addrs(2), addrs(3)))
      t.downReqs.count(r => r.op == DownstreamOpcode.ReadNotSharedDirty.litValue && r.addr == addrs(0)) shouldBe 2
      t.response(third.txn, DownstreamResponseOpcode.Comp, dbid = 73)
      t.readDone(7, words(0))
      t.idle()
      t.upSnps shouldBe 0
    }
  }

  it should "answer SnpUniqueFwd by invalidating and forwarding UD/SC data with DCT" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (dut, t) =>
      val dirty = BigInt(0x1000) // Slice 0
      val clean = BigInt(0x1040) // Slice 1
      val absent = BigInt(0x1080) // Slice 2, never filled
      val dw = Seq(BigInt(0xd1), BigInt(0xd2))
      val cw = Seq(BigInt(0xc1), BigInt(0xc2))
      t.acquire(dirty, 1, dw, resp = 6); t.readDone(1, dw); t.idle()
      t.acquire(clean, 2, cw, resp = 1); t.readDone(2, cw); t.idle()

      def snoop(addr: BigInt, txn: Int, fwdTxn: Int): Unit = {
        val s = dut.io.downSnp.bits
        s.opcode.poke(DownstreamSnoopOpcode.SnpUniqueFwd)
        s.addr.poke((addr >> 3).U)
        s.txnID.poke(txn.U)
        s.srcID.poke(home.U)
        s.fwdNID.poke(30.U)
        s.fwdTxnID.poke(fwdTxn.U)
        s.retToSrc.poke(false.B)
        s.ns.poke(false.B)
        s.traceTag.poke(false.B)
        dut.io.downSnp.valid.poke(true.B)
        t.until(s"Snoop $txn ready")(dut.io.downSnp.ready.peek().litToBoolean)
        t.tick()
        dut.io.downSnp.valid.poke(false.B)
      }
      def dct(fwdTxn: Int, snpTxn: Int, w: Seq[BigInt], resp: Int): Unit = {
        t.until(s"DCT $fwdTxn")(t.downDats.count(_.txn == fwdTxn) == 2)
        val beats = t.downDats.filter(_.txn == fwdTxn)
        beats.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.CompData.litValue)
        beats.map(_.tgt).distinct shouldBe Seq(BigInt(30))
        beats.map(_.homeNID).distinct shouldBe Seq(BigInt(home))
        beats.map(_.dbID).distinct shouldBe Seq(BigInt(snpTxn))
        beats.map(_.resp).distinct shouldBe Seq(BigInt(resp))
        beats.map(_.id) shouldBe Seq(0, 2)
        beats.map(_.data) shouldBe w
      }

      // UD: no data to Home; SnpRespFwded I with FwdState UD_PD, dirty data forwarded.
      snoop(dirty, 310, 70)
      t.until("SnpRespFwded UD")(t.downRsps.exists(_.txn == 310))
      t.downRsps.find(_.txn == 310).get shouldBe DRsp(DownstreamResponseOpcode.SnpRespFwded.litValue, 310, home, 0, 6)
      dct(70, 310, dw, resp = 6)
      t.idle()
      t.downDats.exists(_.txn == 310) shouldBe false

      // SC: SnpRespFwded I, forwarding UC (Home has removed every other copy).
      snoop(clean, 311, 71)
      t.until("SnpRespFwded UC")(t.downRsps.exists(_.txn == 311))
      t.downRsps.find(_.txn == 311).get shouldBe DRsp(DownstreamResponseOpcode.SnpRespFwded.litValue, 311, home, 0, 2)
      dct(71, 311, cw, resp = 2)
      t.idle()

      // Miss: plain SnpResp I, no DCT.
      val datBefore = t.downDats.size
      snoop(absent, 312, 72)
      t.until("SnpResp on miss")(t.downRsps.exists(_.txn == 312))
      t.downRsps.find(_.txn == 312).get shouldBe DRsp(DownstreamResponseOpcode.SnpResp.litValue, 312, home, 0, 0)
      t.idle()
      t.downDats.size shouldBe datBefore

      // Both lines were invalidated: each read misses again.
      t.acquire(dirty, 3, dw, resp = 1); t.readDone(3, dw); t.idle()
      t.acquire(clean, 4, cw, resp = 1); t.readDone(4, cw)
      t.upSnps shouldBe 0
    }
  }

  it should "arbitrate all four Slices and MMIO on shared channels without losing or mixing flits" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (dut, t) =>
      val addrs = (0 until 4).map(s => BigInt(0x2000 + 0x40 * s)) // Slice s, set 0
      val words = addrs.indices.map(s => Seq(BigInt(0x5000 + s), (BigInt(1) << 200) + s))
      val mmio = BigInt("80000000", 16)
      val mmioTxn = (BigInt(1) << (ChiParams().txnIdBits - 1)) | 0

      // TXREQ: four Slices and MMIO all wait behind a stalled downReq.
      dut.io.downReq.ready.poke(false.B)
      addrs.indices.foreach(s => t.issue(addrs(s), 1 + s, CompactChiOpcode.Req.ReadOnce))
      t.issue(mmio, 5, CompactChiOpcode.Req.ReadNoSnp)
      for (_ <- 0 until 8) t.tick()
      dut.io.downReq.valid.expect(true.B)
      t.downReqs shouldBe empty
      dut.io.downReq.ready.poke(true.B)
      t.until("five downstream requests")(t.downReqs.size == 5)
      for (_ <- 0 until 8) t.tick()
      t.downReqs.size shouldBe 5
      val reads = addrs.map(a => t.downReqs.find(_.addr == a).get)
      reads.map(_.op).distinct shouldBe Seq(DownstreamOpcode.ReadNotSharedDirty.litValue)
      reads.map(r => downSlice(r.txn)) shouldBe (0 until 4)
      reads.map(_.txn).distinct.size shouldBe 4
      t.downReqs.find(_.addr == mmio).get shouldBe
        DReq(DownstreamOpcode.ReadNoSnp.litValue, mmio, mmioTxn, 1, home, 0, false)

      // Upstream DAT and downstream TXRSP: four refills (UD) finish while both are stalled.
      dut.io.upDat.ready.poke(false.B)
      dut.io.downTxRsp.ready.poke(false.B)
      for (s <- addrs.indices.reverse)
        t.downData(reads(s).txn, DownstreamDataOpcode.CompData, words(s), resp = 6, dbid = 80 + s)
      for (_ <- 0 until 8) t.tick()
      dut.io.upDat.valid.expect(true.B)
      dut.io.downTxRsp.valid.expect(true.B)
      t.upDats shouldBe empty
      t.downRsps shouldBe empty
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      addrs.indices.foreach(s => t.readDone(1 + s, words(s)))
      t.until("four refill CompAcks")(t.downRsps.size == 4)
      t.downRsps.map(_.txn).sorted shouldBe (80 until 84).map(BigInt(_))
      t.downRsps.foreach(r => r shouldBe DRsp(DownstreamResponseOpcode.CompAck.litValue, r.txn, home, 0, 0))
      t.downData(mmioTxn, DownstreamDataOpcode.CompData, Seq(BigInt(0x9a), BigInt(0x9b)), resp = 0, dbid = 0)
      t.readDone(5, Seq(BigInt(0x9a), BigInt(0x9b)))
      t.idle()

      // TXDAT: SnpUnique on all four UD lines while downTxDat is stalled.
      dut.io.downTxDat.ready.poke(false.B)
      for (s <- addrs.indices) {
        val b = dut.io.downSnp.bits
        b.opcode.poke(DownstreamSnoopOpcode.SnpUnique)
        b.addr.poke((addrs(s) >> 3).U)
        b.txnID.poke((320 + s).U)
        b.srcID.poke(home.U)
        b.fwdNID.poke(0.U)
        b.fwdTxnID.poke(0.U)
        b.retToSrc.poke(false.B)
        b.ns.poke(false.B)
        b.traceTag.poke(false.B)
        dut.io.downSnp.valid.poke(true.B)
        t.until(s"Snoop $s ready")(dut.io.downSnp.ready.peek().litToBoolean)
        t.tick()
        dut.io.downSnp.valid.poke(false.B)
      }
      for (_ <- 0 until 8) t.tick()
      dut.io.downTxDat.valid.expect(true.B)
      t.downDats shouldBe empty
      dut.io.downTxDat.ready.poke(true.B)
      t.until("four SnpRespData")(t.downDats.size == 8)
      for (s <- addrs.indices) {
        val beats = t.downDats.filter(_.txn == 320 + s)
        beats.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.SnpRespData.litValue)
        beats.map(_.tgt).distinct shouldBe Seq(BigInt(home))
        beats.map(_.resp).distinct shouldBe Seq(BigInt(4)) // I_PD
        beats.map(_.id).sorted shouldBe Seq(0, 2)
        beats.sortBy(_.id).map(_.data) shouldBe words(s)
      }
      t.idle()
      t.downRsps.size shouldBe 4
      t.upSnps shouldBe 0
    }
  }

  it should "take Core WriteBackFull data as UD and drop the Core client on Evict" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (dut, t) =>
      val a = BigInt(0x1000) // Slice 0
      val b = BigInt(0x1040) // Slice 1
      val aw = Seq(BigInt(0xa0), BigInt(0xa1))
      val nw = Seq(BigInt(0xbeef0), (BigInt(1) << 240) + 0xbeef1) // Core-written data
      val bw = Seq(BigInt(0xb0), BigInt(0xb1))

      // ReadUnique miss: downstream ReadUnique, Home UC, Core CompData UC + CompAck.
      t.issue(a, 1, CompactChiOpcode.Req.ReadUnique, expData = Some(true))
      t.until("ReadUnique")(t.downReqs.size == 1)
      val ru = t.downReqs.head
      ru.op shouldBe DownstreamOpcode.ReadUnique.litValue
      ru.expCompAck shouldBe true
      t.downData(ru.txn, DownstreamDataOpcode.CompData, aw, resp = 2, dbid = 41)
      t.readDone(1, aw)
      t.upDatResp(1) shouldBe 2 // UC
      t.until("refill CompAck")(t.downRsps.exists(_.txn == 41))
      t.coreRsp(CompactChiOpcode.Rsp.CompAck, t.upDatDbid(1))
      t.idle()
      dut.io.resources.responses.expect(0.U)

      // WriteBackFull: CompDBIDResp, then CopyBackWrData UC_PD to that DBID; no downstream traffic.
      t.evt(a, 2, CompactChiOpcode.Evt.WriteBackFull)
      t.until("CompDBIDResp")(t.upRsps.exists(_.txn == 2))
      val c = t.upRsps.find(_.txn == 2).get
      c.op shouldBe CompactChiOpcode.Rsp.CompDBIDResp.litValue
      c.tgt shouldBe 2
      c.respErr shouldBe 0
      t.coreData(CompactChiOpcode.Dat.CopyBackWrData, c.dbID, nw, resp = 6)
      t.idle()
      t.downReqs.size shouldBe 1
      t.hit(a, 3, nw)

      // ReadShared then Evict: Comp to the Core, line stays in L2 without a client.
      t.issue(b, 4, CompactChiOpcode.Req.ReadShared, expData = Some(true))
      t.until("ReadNotSharedDirty")(t.downReqs.size == 2)
      t.downReqs(1).op shouldBe DownstreamOpcode.ReadNotSharedDirty.litValue
      t.downData(t.downReqs(1).txn, DownstreamDataOpcode.CompData, bw, resp = 1, dbid = 44)
      t.readDone(4, bw)
      t.upDatResp(4) shouldBe 1 // SC
      t.until("refill CompAck")(t.downRsps.exists(_.txn == 44))
      t.coreRsp(CompactChiOpcode.Rsp.CompAck, t.upDatDbid(4))
      t.idle()
      t.evt(b, 5, CompactChiOpcode.Evt.Evict)
      t.until("Evict Comp")(t.upRsps.exists(_.txn == 5))
      t.upRsps.find(_.txn == 5).get.op shouldBe CompactChiOpcode.Rsp.Comp.litValue
      t.idle()

      // Home SnpUnique: neither line has a Core client, so L2 answers alone.
      t.homeSnoop(DownstreamSnoopOpcode.SnpUnique, a, 330)
      t.until("SnpRespData UD")(t.downDats.count(_.txn == 330) == 2)
      val sd = t.downDats.filter(_.txn == 330)
      sd.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.SnpRespData.litValue)
      sd.map(_.resp).distinct shouldBe Seq(BigInt(4)) // I_PD: the written-back data is dirty
      sd.sortBy(_.id).map(_.data) shouldBe nw
      t.homeSnoop(DownstreamSnoopOpcode.SnpUnique, b, 331)
      t.until("SnpResp SC")(t.downRsps.exists(_.txn == 331))
      t.downRsps.find(_.txn == 331).get shouldBe DRsp(DownstreamResponseOpcode.SnpResp.litValue, 331, home, 0, 0)
      t.idle()
      t.upSnps shouldBe 0
      t.downReqs.size shouldBe 2
    }
  }

  it should "upgrade with ReadUnique/MakeUnique and return Core dirty data on a Home Snoop" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (_, t) =>
      val c = BigInt(0x1080) // Slice 2
      val d = BigInt(0x10c0) // Slice 3
      val sw = Seq(BigInt(0xc0), BigInt(0xc1))
      val cw = Seq(BigInt(0xcc0), (BigInt(1) << 220) + 0xcc1) // Core-written data
      val dw = Seq(BigInt(0xdd0), (BigInt(1) << 210) + 0xdd1)

      def coreAck(dbid: BigInt): Unit = {
        t.coreRsp(CompactChiOpcode.Rsp.CompAck, dbid)
        t.idle()
      }
      /** Home SnpUnique on a line the Core owns: SnpToInvalid upstream, Core
        * SnpRespData I_PD, then downstream SnpRespData I_PD with the Core data. */
      def snoopCore(addr: BigInt, txn: Int, w: Seq[BigInt]): Unit = {
        val snps = t.upSnpLog.size
        t.homeSnoop(DownstreamSnoopOpcode.SnpUnique, addr, txn)
        t.until(s"upstream Snoop $txn")(t.upSnpLog.size == snps + 1)
        val (op, snpTxn, _) = t.upSnpLog.last
        op shouldBe CompactChiOpcode.Snp.SnpToInvalid.litValue
        t.downDats.exists(_.txn == txn) shouldBe false
        t.coreData(CompactChiOpcode.Dat.SnpRespData, snpTxn, w, resp = 4)
        t.until(s"SnpRespData $txn")(t.downDats.count(_.txn == txn) == 2)
        val beats = t.downDats.filter(_.txn == txn)
        beats.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.SnpRespData.litValue)
        beats.map(_.resp).distinct shouldBe Seq(BigInt(4))
        beats.sortBy(_.id).map(_.data) shouldBe w
        t.idle()
      }

      // ReadShared miss -> SC, then ReadUnique on SC upgrades through downstream ReadUnique.
      t.issue(c, 1, CompactChiOpcode.Req.ReadShared, expData = Some(true))
      t.until("ReadNotSharedDirty")(t.downReqs.size == 1)
      t.downData(t.downReqs(0).txn, DownstreamDataOpcode.CompData, sw, resp = 1, dbid = 41)
      t.readDone(1, sw)
      t.until("refill CompAck 41")(t.downRsps.exists(_.txn == 41))
      coreAck(t.upDatDbid(1))
      t.issue(c, 2, CompactChiOpcode.Req.ReadUnique, expData = Some(true))
      t.until("ReadUnique upgrade")(t.downReqs.size == 2)
      val ru = t.downReqs(1)
      ru.op shouldBe DownstreamOpcode.ReadUnique.litValue
      ru.addr shouldBe c
      ru.expCompAck shouldBe true
      t.downData(ru.txn, DownstreamDataOpcode.CompData, sw, resp = 2, dbid = 42)
      t.readDone(2, sw)
      t.upDatResp(2) shouldBe 2 // UC
      t.until("refill CompAck 42")(t.downRsps.exists(_.txn == 42))
      coreAck(t.upDatDbid(2))
      t.upSnps shouldBe 0
      snoopCore(c, 340, cw)

      // MakeUnique miss: downstream MakeUnique, Home Comp UC, Core Comp, CompAck on both sides.
      t.issue(d, 3, CompactChiOpcode.Req.MakeUnique, expData = Some(false))
      t.until("MakeUnique")(t.downReqs.size == 3)
      val mu = t.downReqs(2)
      mu.op shouldBe DownstreamOpcode.MakeUnique.litValue
      mu.addr shouldBe d
      mu.expCompAck shouldBe true
      t.response(mu.txn, DownstreamResponseOpcode.Comp, dbid = 43, resp = 2)
      t.until("Core Comp")(t.upRsps.exists(_.txn == 3))
      val comp = t.upRsps.find(_.txn == 3).get
      comp.op shouldBe CompactChiOpcode.Rsp.Comp.litValue
      comp.respErr shouldBe 0
      t.upDats.exists(_.txn == 3) shouldBe false
      t.until("MakeUnique CompAck 43")(t.downRsps.exists(_.txn == 43))
      coreAck(comp.dbID)
      snoopCore(d, 341, dw)
      t.downReqs.size shouldBe 3
    }
  }

  it should "answer non-forwarding Snoops on dirty lines in L2 and in the Core" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (_, t) =>
      val a = BigInt(0x1000) // Slice 0, L2 UD, no client
      val b = BigInt(0x1040) // Slice 1, L2 UD, no client
      val e = BigInt(0x1080) // Slice 2, Core UC then dirty
      val aw = Seq(BigInt(0xa0), BigInt(0xa1))
      val bw = Seq(BigInt(0xb0), BigInt(0xb1))
      val ew = Seq(BigInt(0xe0), BigInt(0xe1))
      val cw = Seq(BigInt(0xce0), (BigInt(1) << 230) + 0xce1) // Core-written data
      t.acquire(a, 1, aw, resp = 6); t.readDone(1, aw); t.idle()
      t.acquire(b, 2, bw, resp = 6); t.readDone(2, bw); t.idle()

      def respData(txn: Int, resp: Int, w: Seq[BigInt]): Unit = {
        t.until(s"SnpRespData $txn")(t.downDats.count(_.txn == txn) == 2)
        val beats = t.downDats.filter(_.txn == txn)
        beats.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.SnpRespData.litValue)
        beats.map(_.tgt).distinct shouldBe Seq(BigInt(home))
        beats.map(_.resp).distinct shouldBe Seq(BigInt(resp))
        beats.sortBy(_.id).map(_.data) shouldBe w
        t.idle()
        t.downRsps.exists(_.txn == txn) shouldBe false
      }
      def resp(txn: Int, r: Int): Unit = {
        t.until(s"SnpResp $txn")(t.downRsps.exists(_.txn == txn))
        t.downRsps.find(_.txn == txn).get shouldBe DRsp(DownstreamResponseOpcode.SnpResp.litValue, txn, home, r, 0)
        t.idle()
        t.downDats.exists(_.txn == txn) shouldBe false
      }

      // a: SnpOnce keeps UD (SnpRespData_UD), SnpCleanShared passes dirty (UC_PD),
      // then the clean UC line answers SnpShared without data (SC), SnpUnique (I).
      t.homeSnoop(DownstreamSnoopOpcode.SnpOnce, a, 350); respData(350, 2, aw)
      t.homeSnoop(DownstreamSnoopOpcode.SnpCleanShared, a, 351); respData(351, 6, aw)
      t.homeSnoop(DownstreamSnoopOpcode.SnpShared, a, 352); resp(352, 1)
      t.homeSnoop(DownstreamSnoopOpcode.SnpUnique, a, 353); resp(353, 0)

      // b: SnpShared passes dirty and keeps SC (SC_PD); SnpClean on SC is SnpResp_SC.
      t.homeSnoop(DownstreamSnoopOpcode.SnpShared, b, 354); respData(354, 5, bw)
      t.homeSnoop(DownstreamSnoopOpcode.SnpClean, b, 355); resp(355, 1)
      t.hit(b, 3, bw)

      // e: the Core holds UC and writes it; SnpShared becomes SnpToShared and the
      // Core's SnpRespData_SC_PD goes downstream as SC_PD with the Core data.
      val reads = t.downReqs.size
      t.issue(e, 4, CompactChiOpcode.Req.ReadUnique, expData = Some(true))
      t.until("ReadUnique")(t.downReqs.size == reads + 1)
      t.downData(t.downReqs.last.txn, DownstreamDataOpcode.CompData, ew, resp = 2, dbid = 44)
      t.readDone(4, ew)
      t.until("refill CompAck 44")(t.downRsps.exists(_.txn == 44))
      t.coreRsp(CompactChiOpcode.Rsp.CompAck, t.upDatDbid(4))
      t.idle()
      val snps = t.upSnpLog.size
      t.homeSnoop(DownstreamSnoopOpcode.SnpShared, e, 356)
      t.until("SnpToShared")(t.upSnpLog.size == snps + 1)
      t.upSnpLog.last._1 shouldBe CompactChiOpcode.Snp.SnpToShared.litValue
      t.coreData(CompactChiOpcode.Dat.SnpRespData, t.upSnpLog.last._2, cw, resp = 5)
      respData(356, 5, cw)
      // L2 keeps a clean SC copy of the Core data.
      t.hit(e, 5, cw)
      t.downReqs.size shouldBe reads + 1
    }
  }

  it should "refill from DataSepResp + RespSepData in either order and CompAck to RespSepData" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (_, t) =>
      val sn = 12 // DataSepResp source (DMT from a Subordinate)
      val a = BigInt(0x1000) // Slice 0
      val b = BigInt(0x1040) // Slice 1
      val aw = Seq(BigInt(0x5a0), BigInt(0x5a1))
      val bw = Seq(BigInt(0x5b0), BigInt(0x5b1))

      def read(addr: BigInt, txn: Int): DReq = {
        val before = t.downReqs.size
        t.issue(addr, txn, CompactChiOpcode.Req.ReadOnce)
        t.until(s"ReadNotSharedDirty $txn")(t.downReqs.size == before + 1)
        val r = t.downReqs.last
        r.op shouldBe DownstreamOpcode.ReadNotSharedDirty.litValue
        r.addr shouldBe addr
        r
      }
      def ack(dbid: Int): Unit = {
        t.until(s"CompAck $dbid")(t.downRsps.exists(_.txn == dbid))
        t.downRsps.filter(_.txn == dbid) shouldBe Seq(DRsp(DownstreamResponseOpcode.CompAck.litValue, dbid, home, 0, 0))
      }

      // RespSepData first: no CompAck until the data, which carries no completion.
      val ra = read(a, 1)
      t.response(ra.txn, DownstreamResponseOpcode.RespSepData, dbid = 61, resp = 1)
      for (_ <- 0 until 8) t.tick()
      t.downRsps shouldBe empty
      t.upDats shouldBe empty
      t.downData(ra.txn, DownstreamDataOpcode.DataSepResp, aw, resp = 1, dbid = 99, src = sn, homeNid = sn)
      t.readDone(1, aw)
      ack(61)
      t.idle()

      // Data first: L2 still waits for RespSepData before the CompAck.
      val rb = read(b, 2)
      t.downData(rb.txn, DownstreamDataOpcode.DataSepResp, bw, resp = 1, dbid = 98, src = sn, homeNid = sn)
      for (_ <- 0 until 8) t.tick()
      t.downRsps.exists(_.txn == 62) shouldBe false
      t.downRsps.exists(_.txn == 98) shouldBe false
      t.response(rb.txn, DownstreamResponseOpcode.RespSepData, dbid = 62, resp = 1)
      t.readDone(2, bw)
      ack(62)
      t.idle()
      t.downRsps.size shouldBe 2

      t.hit(a, 3, aw)
      t.hit(b, 4, bw)
    }
  }

  it should "report DERR for RespErr/Poison refills and NDERR without installing the line" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (_, t) =>
      val x = BigInt(0x1000) // Slice 0: DERR
      val y = BigInt(0x1040) // Slice 1: Poison
      val z = BigInt(0x1080) // Slice 2: NDERR
      val w = Seq(BigInt(0xe0), BigInt(0xe1))
      def errs(txn: Int): Seq[BigInt] = t.upDats.filter(_.txn == txn).map(_.respErr).toSeq
      def fill(addr: BigInt, txn: Int, respErr: Int, poison: Int): Unit = {
        val before = t.downReqs.size
        t.issue(addr, txn, CompactChiOpcode.Req.ReadOnce)
        t.until(s"read $txn")(t.downReqs.size == before + 1)
        t.downData(t.downReqs.last.txn, DownstreamDataOpcode.CompData, w, resp = 1, dbid = 40 + txn,
          respErr = respErr, poison = poison)
        t.until(s"CompData $txn")(t.upDats.count(_.txn == txn) == 2)
        t.until(s"CompAck $txn")(t.downRsps.exists(_.txn == 40 + txn))
        t.idle()
      }

      // DERR and Poison: data is delivered as DERR and the line stays, still marked DERR.
      fill(x, 1, respErr = 2, poison = 0)
      errs(1).last shouldBe 2
      fill(y, 2, respErr = 0, poison = 1)
      errs(2).last shouldBe 2
      t.hit(x, 3, w); errs(3) shouldBe Seq(2, 2)
      t.hit(y, 4, w); errs(4) shouldBe Seq(2, 2)

      // NDERR: NDERR upstream, nothing installed, so the next read misses again.
      fill(z, 5, respErr = 3, poison = 0)
      errs(5) shouldBe Seq(3, 3)
      fill(z, 6, respErr = 0, poison = 0)
      errs(6) shouldBe Seq(0, 0)
      t.upDats.filter(_.txn == 6).map(_.data).toSeq shouldBe w
      t.upSnps shouldBe 0
    }
  }

  it should "complete StashShared/StashUnique with CompStash only when ExpCompStash is set" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (dut, t) =>
      val a = BigInt(0x1000) // Slice 0
      val b = BigInt(0x1040) // Slice 1
      val aw = Seq(BigInt(0x7a0), BigInt(0x7a1))
      val bw = Seq(BigInt(0x7b0), BigInt(0x7b1))

      // StashShared miss, ExpCompStash=1: ReadNotSharedDirty, then CompStash and no CompData.
      t.issue(a, 1, CompactChiOpcode.Req.StashShared, expData = Some(false), expStash = true)
      t.until("stash read")(t.downReqs.size == 1)
      t.downReqs(0).op shouldBe DownstreamOpcode.ReadNotSharedDirty.litValue
      t.downData(t.downReqs(0).txn, DownstreamDataOpcode.CompData, aw, resp = 1, dbid = 41)
      t.until("CompStash")(t.upRsps.exists(_.txn == 1))
      t.upRsps.find(_.txn == 1).get shouldBe URsp(CompactChiOpcode.Rsp.CompStash.litValue, 1, 2, 0, 0)
      t.until("refill CompAck")(t.downRsps.exists(_.txn == 41))
      t.idle()
      t.upDats shouldBe empty
      dut.io.resources.responses.expect(0.U)

      // StashUnique miss, ExpCompStash=0: ReadUnique and no upstream response at all.
      t.issue(b, 2, CompactChiOpcode.Req.StashUnique, expData = Some(false))
      t.until("stash unique read")(t.downReqs.size == 2)
      t.downReqs(1).op shouldBe DownstreamOpcode.ReadUnique.litValue
      t.downData(t.downReqs(1).txn, DownstreamDataOpcode.CompData, bw, resp = 2, dbid = 42)
      t.until("refill CompAck")(t.downRsps.exists(_.txn == 42))
      t.idle()
      t.upRsps.exists(_.txn == 2) shouldBe false

      // StashShared hit, ExpCompStash=1: local CompStash, no downstream request.
      t.issue(a, 3, CompactChiOpcode.Req.StashShared, expData = Some(false), expStash = true)
      t.until("CompStash on hit")(t.upRsps.exists(_.txn == 3))
      t.upRsps.find(_.txn == 3).get.op shouldBe CompactChiOpcode.Rsp.CompStash.litValue
      t.idle()
      t.downReqs.size shouldBe 2

      t.hit(a, 4, aw)
      t.hit(b, 5, bw)
      t.upSnps shouldBe 0
    }
  }

  it should "let Home Snoops downgrade and invalidate a prefetched line" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (dut, t) =>
      val a = BigInt(0x1000) // Slice 0
      val w = Seq(BigInt(0x8a0), BigInt(0x8a1))
      def prefetch(addr: BigInt): Unit = {
        val q = dut.io.prefetchTask
        q.bits.address.poke(addr.U)
        q.bits.unique.poke(false.B)
        q.bits.source.poke(0.U)
        q.bits.traceTag.poke(false.B)
        q.valid.poke(true.B)
        t.until("prefetch ready")(q.ready.peek().litToBoolean)
        t.tick()
        q.valid.poke(false.B)
      }

      prefetch(a)
      t.until("prefetch read")(t.downReqs.size == 1)
      t.downReqs(0).op shouldBe DownstreamOpcode.ReadNotSharedDirty.litValue
      t.downReqs(0).addr shouldBe a
      t.downData(t.downReqs(0).txn, DownstreamDataOpcode.CompData, w, resp = 2, dbid = 41)
      t.until("prefetch CompAck")(t.downRsps.exists(_.txn == 41))
      t.idle()
      t.upRsps shouldBe empty
      t.upDats shouldBe empty

      // A resident line drops a repeated prefetch without a downstream request.
      prefetch(a)
      t.idle()
      t.downReqs.size shouldBe 1

      // SnpShared keeps SC; SnpUnique invalidates; neither reaches the Core.
      t.homeSnoop(DownstreamSnoopOpcode.SnpShared, a, 360)
      t.until("SnpResp SC")(t.downRsps.exists(_.txn == 360))
      t.downRsps.find(_.txn == 360).get shouldBe DRsp(DownstreamResponseOpcode.SnpResp.litValue, 360, home, 1, 0)
      t.idle()
      t.homeSnoop(DownstreamSnoopOpcode.SnpUnique, a, 361)
      t.until("SnpResp I")(t.downRsps.exists(_.txn == 361))
      t.downRsps.find(_.txn == 361).get shouldBe DRsp(DownstreamResponseOpcode.SnpResp.litValue, 361, home, 0, 0)
      t.idle()
      t.downDats shouldBe empty
      t.upSnps shouldBe 0

      // The demand read misses again.
      t.acquire(a, 1, w, resp = 1)
      t.readDone(1, w)
    }
  }

  it should "release one queued victim Snoop only after CompDBIDResp" taggedAs(FocusedTest, SlowTest) in {
    runTop() { (_, t) =>
      val addrs = Seq(0x1080, 0x1280, 0x1480).map(BigInt(_)) // Slice 2, set 0
      val words = addrs.indices.map(i => Seq(BigInt(0x4100 + i), (BigInt(1) << 241) + i))
      for (i <- 0 until 2) {
        t.acquire(addrs(i), 1 + i, words(i), resp = 6); t.readDone(1 + i, words(i)); t.idle()
      }
      val before = t.downReqs.size
      t.issue(addrs(2), 3, CompactChiOpcode.Req.ReadOnce)
      t.until("refill read")(t.downReqs.size > before)
      t.downData(t.downReqs(before).txn, DownstreamDataOpcode.CompData, words(2), resp = 1, dbid = 43)
      t.until("WriteBackFull")(t.downReqs.exists(_.op == DownstreamOpcode.WriteBackFull.litValue))
      val wbf = t.downReqs.find(_.op == DownstreamOpcode.WriteBackFull.litValue).get
      wbf.addr shouldBe addrs(0)

      // A same-address Home Snoop must be blocked until CompDBIDResp.
      t.homeSnoopBlocked(DownstreamSnoopOpcode.SnpUnique, addrs(0), 370, 5)

      // Release the original queued Snoop without injecting another request.
      t.response(wbf.txn, DownstreamResponseOpcode.CompDBIDResp, dbid = 74)
      t.until("SnpResp I after CompDBIDResp")(t.downRsps.exists(_.txn == 370))
      t.downRsps.find(_.txn == 370).get shouldBe DRsp(DownstreamResponseOpcode.SnpResp.litValue, 370, home, 0, 0)

      // The WriteBackFull completes with CopyBackWrData_UD_PD. The line's
      // final requester state is Invalid, while the transferred dirty data
      // retains its dirty/pass-dirty response encoding.
      t.until("victim data")(t.downDats.count(_.txn == 74) == 2)
      val wb = t.downDats.filter(_.txn == 74)
      wb.map(_.op).distinct shouldBe Seq(DownstreamDataOpcode.CopyBackWrData.litValue)
      wb.map(_.resp).distinct shouldBe Seq(BigInt(6)) // UD_PD
      wb.map(_.id) shouldBe Seq(0, 2)
      t.readDone(3, words(2))
      t.idle()
      t.upSnps shouldBe 0

      // The victim is gone; the other two lines hit. Continue observing outputs
      // through these accesses so a delayed duplicate response is also caught.
      t.hit(addrs(1), 4, words(1))
      t.hit(addrs(2), 5, words(2))
      t.downRsps.filter(_.txn == 370).toSeq shouldBe
        Seq(DRsp(DownstreamResponseOpcode.SnpResp.litValue, 370, home, 0, 0))
      t.downDats.filter(_.txn == 370) shouldBe empty
    }
  }

  // T4A_TESTS
}


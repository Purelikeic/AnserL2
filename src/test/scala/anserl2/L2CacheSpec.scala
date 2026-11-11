package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import org.scalatest.tagobjects.Slow

class L2CacheSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "route a miss and its data response through the selected Slice" taggedAs(FocusedTest, SlowTest) in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams(tagAliasBits = 1)
    val d = ChiParams()
    test(new L2CacheCreditHarness(c, d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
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

      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke("h000000000080".U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(4.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)

      var encodedTxn = BigInt(-1)
      for (_ <- 0 until 12) {
        if (dut.io.downReq.valid.peek().litToBoolean && encodedTxn < 0) {
          encodedTxn = dut.io.downReq.bits.txnID.peek().litValue
        }
        dut.clock.step()
      }
      encodedTxn should be >= BigInt(0)
      ((encodedTxn >> p.mshrBits) & 3) shouldBe 2

      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.txnID.poke(encodedTxn.U)
      dut.io.downDat.bits.dbID.poke(7.U)
      dut.io.downDat.bits.homeNID.poke(5.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke("h1111".U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(BigInt("1111", 16)).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)
      var sawEarly = false
      for (_ <- 0 until 10) {
        if (dut.io.upDat.valid.peek().litToBoolean) {
          sawEarly = true
          dut.io.upDat.bits.dataID.expect(0.U)
          dut.io.upDat.bits.data.expect("h1111".U)
        }
        dut.clock.step()
      }
      sawEarly shouldBe true
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.dataID.poke(2.U)
      dut.io.downDat.bits.data.poke("h2222".U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(BigInt("2222", 16)).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)

      var sawUpData = false
      for (_ <- 0 until 16) {
        sawUpData = sawUpData || dut.io.upDat.valid.peek().litToBoolean
        dut.clock.step()
      }
      sawUpData shouldBe true
    }
  }
  it should "train PBOP at s3 and leave it disabled until independent offset learning succeeds" in {
    val c = CompactChiParams(tagAliasBits = 1)
    val d = ChiParams()
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32,
      mshrCount = 2, wbbReserved = 2)
    test(new L2CacheCreditHarness(c, d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.vaddr.poke(0.U)
      dut.io.flush.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.clock.step(3)
      val demandAddress = BigInt("12340000", 16)
      val refills = scala.collection.mutable.Queue.empty[BigInt]
      var refill: Option[(BigInt, Int)] = None
      var demandMask = 0
      var sawPrefetch = false
      var trainCount = 0
      var cmoCount = 0
      var readCount = 0

      def tick(): Unit = {
        if (dut.io.prefetchTraining.valid.peek().litToBoolean) {
          dut.io.prefetchTraining.bits.address.expect(demandAddress.U)
          dut.io.prefetchTraining.bits.source.expect(2.U)
          dut.io.prefetchTraining.bits.unique.expect(false.B)
          trainCount += 1
        }
        dut.io.downDat.valid.poke(refill.nonEmpty.B)
        refill.foreach { case (txn, beat) =>
          dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
          dut.io.downDat.bits.txnID.poke(txn.U)
          dut.io.downDat.bits.dataID.poke((beat * 2).U)
          dut.io.downDat.bits.dbID.poke((txn + 32).U)
          dut.io.downDat.bits.homeNID.poke(8.U)
          dut.io.downDat.bits.resp.poke(1.U)
          dut.io.downDat.bits.respErr.poke(0.U)
          val value = 100 + beat
          dut.io.downDat.bits.data.poke(value.U)
          dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(value).U)
          dut.io.downDat.bits.poison.poke(0.U)
        }
        if (dut.io.downReq.valid.peek().litToBoolean && dut.io.downReq.ready.peek().litToBoolean) {
          val op = dut.io.downReq.bits.opcode.peek().litValue
          if (op == DownstreamOpcode.ReadNotSharedDirty.litValue) {
            refills.enqueue(dut.io.downReq.bits.txnID.peek().litValue)
            readCount += 1
            sawPrefetch ||= dut.io.downReq.bits.addr.peek().litValue != demandAddress
          } else if (op == DownstreamOpcode.CleanShared.litValue) cmoCount += 1
        }
        if (dut.io.upDat.valid.peek().litToBoolean && dut.io.upDat.ready.peek().litToBoolean) {
          dut.io.upDat.bits.txnID.expect(4.U)
          val beat = dut.io.upDat.bits.dataID.peek().litValue.toInt
          (demandMask & (1 << beat)) shouldBe 0
          dut.io.upDat.bits.data.expect((100 + beat).U)
          demandMask |= 1 << beat
        }
        val next = refill.map { case (txn, beat) =>
          if (dut.io.downDat.ready.peek().litToBoolean) {
            if (beat == 0) Some((txn, 1)) else None
          } else Some((txn, beat))
        }.getOrElse(None)
        dut.clock.step()
        refill = next
        if (refill.isEmpty && refills.nonEmpty) refill = Some((refills.dequeue(), 0))
      }

      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadOnce)
      dut.io.req.bits.addr.poke(demandAddress.U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(4.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.expCompData.poke(true.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.io.req.ready.expect(true.B)
      tick()
      dut.io.req.valid.poke(false.B)
      var elapsed = 0
      while ((demandMask != 3 || refill.nonEmpty || refills.nonEmpty) && elapsed < 40) {
        tick()
        elapsed += 1
      }
      demandMask shouldBe 3
      sawPrefetch shouldBe false
      trainCount shouldBe 1
      readCount shouldBe 1

      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.CleanShared)
      dut.io.req.bits.addr.poke(BigInt("12340100", 16).U)
      dut.io.req.bits.txnID.poke(9.U)
      var accepted = false
      elapsed = 0
      while (elapsed < 16 && cmoCount == 0) {
        val fire = dut.io.req.valid.peek().litToBoolean && dut.io.req.ready.peek().litToBoolean
        tick()
        if (fire) { accepted = true; dut.io.req.valid.poke(false.B) }
        elapsed += 1
      }
      accepted shouldBe true
      cmoCount shouldBe 1
      readCount shouldBe 1 // the CMO did not train another prefetch
      trainCount shouldBe 1
    }
  }

  it should "keep external prefetch ingress live with PBOP disabled" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, wbbReserved = 2)
    intercept[IllegalArgumentException] {
      prefetch.PrefetchConfig(pbop = Some(prefetch.BOPParameters.vbop))
    }
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
      prefetchConfig = prefetch.PrefetchConfig(pbop = None))).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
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
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.vaddr.poke(0.U)
      dut.clock.step(3)

      dut.io.prefetchTraining.valid.expect(false.B)
      dut.io.prefetchCompleted.valid.expect(false.B)
      dut.io.prefetchIssued.valid.expect(false.B)
      dut.io.prefetchDropped.valid.expect(false.B)
      dut.io.prefetchTrainingDropped.expect(0.U)
      dut.io.prefetchDelayedTrainingDropped.expect(false.B)

      dut.io.prefetchTask.bits.address.poke("h000000000140".U)
      dut.io.prefetchTask.bits.unique.poke(false.B)
      dut.io.prefetchTask.bits.source.poke(prefetch.PrefetchSource.External.U)
      dut.io.prefetchTask.bits.traceTag.poke(false.B)
      dut.io.prefetchTask.valid.poke(true.B)
      dut.io.prefetchTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.prefetchIssued.valid.expect(false.B)
      dut.io.prefetchDropped.valid.expect(false.B)
    }
  }

  it should "keep CompStash DBID zero after routing a nonzero Slice" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, wbbReserved = 2)
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
      prefetchConfig = prefetch.PrefetchConfig(pbop = None)))
      .withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
      dut.io.flush.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.upRsp.ready.poke(false.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.directorySet.poke(0.U)
      dut.io.directoryWay.poke(0.U)
      dut.io.vaddr.poke(0.U)
      dut.clock.step(4)
      var completions = 0
      var acquisitions = 0
      def tick(): Unit = {
        dut.io.upDat.valid.expect(false.B)
        dut.io.resources.responses.expect(0.U)
        if (dut.io.upRsp.valid.peek().litToBoolean) {
          dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.CompStash)
          dut.io.upRsp.bits.srcID.expect(1.U)
          dut.io.upRsp.bits.tgtID.expect(7.U)
          dut.io.upRsp.bits.txnID.expect(42.U)
          dut.io.upRsp.bits.traceTag.expect(true.B)
          dut.io.upRsp.bits.dbID.expect(0.U)
          dut.io.upRsp.bits.resp.expect(0.U)
          dut.io.upRsp.bits.cBusy.expect(0.U)
          dut.io.upRsp.bits.respErr.expect(CompactChiRespErr.NoError)
          if (dut.io.upRsp.ready.peek().litToBoolean) completions += 1
        }
        dut.clock.step()
      }
      for (expected <- Seq(false, true)) {
        dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.StashShared)
        dut.io.req.bits.addr.poke(0x10c0.U) // Slice 3, local set 0.
        dut.io.req.bits.srcID.poke(7.U)
        dut.io.req.bits.tgtID.poke(1.U)
        dut.io.req.bits.txnID.poke((if (expected) 42 else 41).U)
        dut.io.req.bits.size.poke(6.U)
        dut.io.req.bits.traceTag.poke(true.B)
        dut.io.req.bits.expCompStash.poke(expected.B)
        dut.io.req.bits.expCompData.poke(false.B)
        dut.io.req.bits.excl.poke(false.B)
        dut.io.req.bits.wayValid.poke(false.B)
        dut.io.req.valid.poke(true.B)
        var wait = 0
        while (!dut.io.req.ready.peek().litToBoolean && wait < 40) { tick(); wait += 1 }
        dut.io.req.ready.expect(true.B)
        tick()
        dut.io.req.valid.poke(false.B)
        for (_ <- 0 until 60) {
          if (dut.io.downReq.valid.peek().litToBoolean) {
            acquisitions += 1
            dut.io.downReq.bits.addr.expect(0x10c0.U)
            dut.io.downReq.bits.tgtID.expect(8.U)
            val txn = dut.io.downReq.bits.txnID.peek().litValue
            tick()
            for (beat <- 0 until 2) {
              dut.io.downDat.valid.poke(true.B)
              dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
              dut.io.downDat.bits.srcID.poke(8.U)
              dut.io.downDat.bits.tgtID.poke(1.U)
              dut.io.downDat.bits.txnID.poke(txn.U)
              dut.io.downDat.bits.dbID.poke(55.U)
              dut.io.downDat.bits.homeNID.poke(8.U)
              dut.io.downDat.bits.dataID.poke((beat * 2).U)
              val value = 0x1234 + beat
              dut.io.downDat.bits.data.poke(value.U)
              dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(value).U)
              dut.io.downDat.bits.poison.poke(0.U)
              dut.io.downDat.bits.resp.poke(1.U)
              dut.io.downDat.bits.respErr.poke(0.U)
              dut.io.downDat.bits.traceTag.poke(false.B)
              dut.io.downDat.ready.expect(true.B)
              tick()
            }
            dut.io.downDat.valid.poke(false.B)
          } else tick()
        }
        if (expected) {
          dut.io.upRsp.valid.expect(true.B)
          for (_ <- 0 until 3) tick()
          dut.io.upRsp.ready.poke(true.B)
          tick()
        } else dut.io.upRsp.valid.expect(false.B)
        for (_ <- 0 until 20) tick()
      }
      completions shouldBe 1
      acquisitions shouldBe 1
      Seq(dut.io.resources.mshrs, dut.io.resources.responses, dut.io.resources.writebacks,
        dut.io.resources.requests, dut.io.resources.queues, dut.io.resources.pipeline,
        dut.io.resources.serializers, dut.io.resources.controllers,
        dut.io.resources.retryOwners, dut.io.resources.credits).foreach(_.expect(0.U))
    }
  }

  it should "measure local ReadUnique hit latency after a UC refill" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32,
      mshrCount = 2, wbbReserved = 2)
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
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
      var cycle = 3

      def issue(txn: Int, exp: Boolean = true): Int = {
        dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadUnique)
        dut.io.req.bits.addr.poke("h80".U)
        dut.io.req.bits.size.poke(6.U)
        dut.io.req.bits.srcID.poke(2.U)
        dut.io.req.bits.tgtID.poke(1.U)
        dut.io.req.bits.txnID.poke(txn.U)
        dut.io.req.bits.excl.poke(false.B)
        dut.io.req.bits.expCompData.poke(exp.B)
        dut.io.req.bits.wayValid.poke(false.B)
        dut.io.req.valid.poke(true.B)
        while (!dut.io.req.ready.peek().litToBoolean) { dut.clock.step(); cycle += 1 }
        val start = cycle
        dut.clock.step(); cycle += 1
        dut.io.req.valid.poke(false.B)
        start
      }

      val refillStart = issue(1)
      var downTxn = BigInt(-1)
      var guard = 0
      while (downTxn < 0 && guard < 40) {
        if (dut.io.downReq.valid.peek().litToBoolean) {
          downTxn = dut.io.downReq.bits.txnID.peek().litValue
        }
        dut.clock.step(); cycle += 1; guard += 1
      }
      downTxn should be >= BigInt(0)
      dut.io.upDat.ready.poke(false.B)
      for (beat <- 0 until 2) {
        dut.io.downDat.valid.poke(true.B)
        dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.downDat.bits.txnID.poke(downTxn.U)
        dut.io.downDat.bits.dbID.poke(7.U)
        dut.io.downDat.bits.homeNID.poke(5.U)
        dut.io.downDat.bits.dataID.poke((beat * 2).U)
        val value = 0x1000 + beat
        dut.io.downDat.bits.data.poke(value.U)
        dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(value).U)
        dut.io.downDat.bits.poison.poke(0.U)
        dut.io.downDat.bits.resp.poke(2.U) // install the line as UC
        dut.io.downDat.bits.respErr.poke(0.U)
        dut.clock.step(); cycle += 1
      }
      dut.io.downDat.valid.poke(false.B)

      dut.io.upDat.ready.poke(true.B)
      var responseDbid = BigInt(-1)
      var refillDataIds = Set.empty[BigInt]
      guard = 0
      while (refillDataIds != Set(BigInt(0), BigInt(1)) && guard < 80) {
        if (dut.io.upDat.valid.peek().litToBoolean) {
          dut.io.upDat.bits.txnID.expect(1.U)
          val id = dut.io.upDat.bits.dataID.peek().litValue
          refillDataIds should not contain id
          refillDataIds += id
          if (responseDbid >= 0) dut.io.upDat.bits.dbID.expect(responseDbid.U)
          responseDbid = dut.io.upDat.bits.dbID.peek().litValue
        }
        dut.clock.step(); cycle += 1; guard += 1
      }
      refillDataIds shouldBe Set(BigInt(0), BigInt(1))
      responseDbid should be >= BigInt(0)
      dut.io.upRspIn.valid.poke(true.B)
      dut.io.upRspIn.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
      dut.io.upRspIn.bits.srcID.poke(2.U)
      dut.io.upRspIn.bits.txnID.poke(responseDbid.U)
      dut.io.upRspIn.bits.respErr.poke(0.U)
      dut.clock.step(); cycle += 1
      dut.io.upRspIn.valid.poke(false.B)
      while (dut.io.resources.mshrs.peek().litValue != 0 ||
        dut.io.resources.responses.peek().litValue != 0) {
        dut.clock.step(); cycle += 1
      }

      // The requester already owns the line. CPL2 grants this reread locally.
      val selfStart = issue(9)
      var selfDataCycle = -1
      var selfGuard = 0
      var selfSnoop = false
      var selfDbid = BigInt(-1)
      while (selfDataCycle < 0 && selfGuard < 30) {
        dut.io.downReq.valid.expect(false.B)
        selfSnoop ||= dut.io.upSnp.valid.peek().litToBoolean
        if (dut.io.upDat.valid.peek().litToBoolean) {
          selfDataCycle = cycle
          selfDbid = dut.io.upDat.bits.dbID.peek().litValue
          dut.io.upDat.bits.dataID.expect(0.U)
          dut.io.upDat.bits.data.expect(0x1000.U)
        }
        dut.clock.step(); cycle += 1; selfGuard += 1
      }
      selfDataCycle should be >= 0
      selfSnoop shouldBe false
      selfDbid should be >= BigInt(0)
      (selfDataCycle - selfStart) shouldBe 4
      selfGuard = 0
      while (dut.io.upDat.valid.peek().litToBoolean && selfGuard < 4) {
        dut.clock.step(); cycle += 1; selfGuard += 1
      }
      dut.io.upRspIn.valid.poke(true.B)
      dut.io.upRspIn.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
      dut.io.upRspIn.bits.srcID.poke(2.U)
      dut.io.upRspIn.bits.txnID.poke(selfDbid.U)
      dut.io.upRspIn.bits.respErr.poke(0.U)
      dut.clock.step(); cycle += 1
      dut.io.upRspIn.valid.poke(false.B)
      while (dut.io.resources.mshrs.peek().litValue != 0 ||
        dut.io.resources.responses.peek().litValue != 0) {
        dut.clock.step(); cycle += 1
      }

      // The same owner can request permissions alone; backpressure must not
      // turn the Comp into CompData or allocate a second completion context.
      dut.io.upRsp.ready.poke(false.B)
      issue(10, exp = false)
      guard = 0
      while (!dut.io.upRsp.valid.peek().litToBoolean && guard < 30) {
        dut.io.upDat.valid.expect(false.B)
        dut.io.upSnp.valid.expect(false.B)
        dut.io.downReq.valid.expect(false.B)
        dut.clock.step(); guard += 1
      }
      dut.io.upRsp.valid.expect(true.B)
      val permissionDbid = dut.io.upRsp.bits.dbID.peek().litValue
      for (_ <- 0 until 4) {
        dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
        dut.io.upRsp.bits.txnID.expect(10.U)
        dut.io.upRsp.bits.resp.expect(2.U)
        dut.io.upRsp.bits.dbID.expect(permissionDbid.U)
        dut.io.upDat.valid.expect(false.B)
        dut.io.resources.mshrs.expect(0.U)
        dut.clock.step()
      }
      dut.io.upRsp.ready.poke(true.B)
      dut.clock.step()
      dut.io.upRspIn.valid.poke(true.B)
      dut.io.upRspIn.bits.txnID.poke(permissionDbid.U)
      dut.io.upRspIn.bits.traceTag.poke(true.B)
      dut.clock.step()
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upRspIn.bits.traceTag.poke(false.B)
      dut.io.resources.responses.expect(0.U)

      // ReadUnique creates an upstream client, so retire that client with Evict
      // before measuring the local UC hit path.
      dut.io.upRsp.ready.poke(false.B)
      dut.io.evt.bits.opcode.poke(CompactChiOpcode.Evt.Evict)
      dut.io.evt.bits.addr.poke("h80".U)
      dut.io.evt.bits.srcID.poke(2.U)
      dut.io.evt.bits.tgtID.poke(1.U)
      dut.io.evt.bits.txnID.poke(3.U)
      dut.io.evt.bits.wayValid.poke(false.B)
      dut.io.evt.bits.traceTag.poke(false.B)
      dut.io.evt.valid.poke(true.B)
      while (!dut.io.evt.ready.peek().litToBoolean) { dut.clock.step(); cycle += 1 }
      dut.clock.step(); cycle += 1
      dut.io.evt.valid.poke(false.B)
      guard = 0
      while (!dut.io.upRsp.valid.peek().litToBoolean && guard < 30) {
        dut.clock.step(); cycle += 1; guard += 1
      }
      dut.io.upRsp.valid.expect(true.B)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
      dut.io.upRsp.ready.poke(true.B)
      dut.clock.step(); cycle += 1

      val hitStart = issue(2)
      var hitDataCycle = -1
      var hitGuard = 0
      while (hitDataCycle < 0 && hitGuard < 30) {
        dut.io.downReq.valid.expect(false.B)
        if (dut.io.upDat.valid.peek().litToBoolean) {
          hitDataCycle = cycle
          dut.io.upDat.bits.opcode.expect(CompactChiOpcode.Dat.CompData)
          dut.io.upDat.bits.dataID.expect(0.U)
          dut.io.upDat.bits.data.expect(0x1000.U)
        }
        dut.clock.step(); cycle += 1; hitGuard += 1
      }
      hitDataCycle should be >= 0
      // Idle cchiDatQueue flows, and CCHITXDAT offers the critical beat
      // in the accept cycle. The two bubbles used to make this 6.
      (hitDataCycle - hitStart) shouldBe 4
      refillStart should be >= 3
    }
  }
}

package anserl2

import anserl2.compactchi._

import chisel3._
import chisel3.util._
import chiseltest._
import chiseltest.experimental.observe
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

/** Test-only observations prove both producers contend at the real top seam. */
private class PrefetchArbitrationHarness(p: CacheParams, cfg: prefetch.BOPParameters, reserve: Int)
  extends L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
    prefetchConfig = prefetch.PrefetchConfig(pbop = Some(cfg), localBopMshrReserve = reserve)) {
  val arbitration = IO(new Bundle {
    val local = Output(Valid(new prefetch.PrefetchRequest(p)))
    val offer = Output(Valid(new PrefetchReq(p)))
    val ready = Output(Bool())
    val held = Output(Bool())
  })
  arbitration.local.valid := observe(cache.bops.head.io.req.valid)
  arbitration.local.bits := observe(cache.bops.head.io.req.bits)
  arbitration.offer.valid := observe(cache.pftArb.io.out.valid)
  arbitration.offer.bits := observe(cache.pftArb.io.out.bits)
  arbitration.ready := observe(cache.pftArb.io.out.ready)
  arbitration.held := observe(cache.pftArb.io.held)
}

class PrefetchArbitrationSpec extends AnyFlatSpec with IndexedTreadleTester with Matchers {
  for ((held, duplicateQueued, pressure) <- Seq((false, false, false), (true, false, false),
    (false, true, false), (false, false, true))) {
    it should s"arbitrate external and learned PBOP with held=$held, duplicateQueued=$duplicateQueued and pressure=$pressure" taggedAs(FocusedTest, SlowTest) in {
      val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, wbbReserved = 2)
      val cfg = prefetch.BOPParameters.pbop.copy(rrTableEntries = 8, rrTagBits = 8,
        scoreBits = 1, roundMax = 4, dQLatency = 1, offsetList = Seq(1))
      val trigger = BigInt(0x1080)
      val predicted = trigger + 64
      val external = if (duplicateQueued) predicted else if (pressure) BigInt(0x12c0) else BigInt(0x1140)
      val blocker = BigInt(0x11c0) // same Slice as PBOP, different set/address
      val externalUnique = !duplicateQueued
      test(new PrefetchArbitrationHarness(p, cfg, if (pressure) 1 else 0)) { dut =>
        dut.io.l2NodeId.poke(1.U)
        dut.io.homeNodeId.poke(8.U)
        dut.io.flush.poke(false.B)
        dut.io.req.valid.poke(false.B)
        dut.io.evt.valid.poke(false.B)
        dut.io.prefetchTask.valid.poke(false.B)
        dut.io.upRspIn.valid.poke(false.B)
        dut.io.upDatIn.valid.poke(false.B)
        dut.io.upRsp.ready.poke(true.B)
        dut.io.upDat.ready.poke(true.B)
        dut.io.upSnp.ready.poke(true.B)
        dut.io.downReq.ready.poke(true.B)
        dut.io.downRsp.valid.poke(false.B)
        dut.io.downDat.valid.poke(false.B)
        dut.io.downSnp.valid.poke(false.B)
        dut.io.downTxRsp.ready.poke(true.B)
        dut.io.downTxDat.ready.poke(true.B)
        dut.io.vaddr.poke(0.U)
        dut.io.directorySet.poke(0.U)
        dut.io.directoryWay.poke(0.U)
        val requests = mutable.Map.empty[BigInt, BigInt]
        val delivered = mutable.Map.empty[BigInt, Set[Int]].withDefaultValue(Set.empty)
        val pending = mutable.Queue.empty[(BigInt, BigInt)]
        var returning: Option[(BigInt, BigInt, Int)] = None
        val issued = mutable.ArrayBuffer.empty[(BigInt, Int, Boolean, Boolean)]
        val completed = mutable.ArrayBuffer.empty[(BigInt, Int, Boolean)]
        val acquires = mutable.Map.empty[BigInt, Int].withDefaultValue(0)
        val awaitingAck = mutable.Map.empty[BigInt, Boolean]
        var triggerTrained = false
        var training = 0
        var externalHandshakes = 0
        var duplicateDrops = 0
        def bytes(address: BigInt, beat: Int): BigInt = address ^ (BigInt(0x55aa) << (beat * 8))
        def tick(): Unit = {
          dut.io.downDat.valid.poke(returning.nonEmpty.B)
          returning.foreach { case (txn, address, beat) =>
            dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
            dut.io.downDat.bits.srcID.poke(8.U)
            dut.io.downDat.bits.tgtID.poke(1.U)
            dut.io.downDat.bits.txnID.poke(txn.U)
            dut.io.downDat.bits.dbID.poke((txn + 32).U)
            dut.io.downDat.bits.homeNID.poke(8.U)
            dut.io.downDat.bits.dataID.poke((beat * 2).U)
            dut.io.downDat.bits.resp.poke((if (externalUnique && address == external) 2 else 1).U)
            dut.io.downDat.bits.respErr.poke(0.U)
            dut.io.downDat.bits.traceTag.poke((address == external).B)
            val value = bytes(address, beat)
            dut.io.downDat.bits.data.poke(value.U)
            dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(value).U)
            dut.io.downDat.bits.poison.poke(0.U)
          }
          if (dut.io.downTxRsp.valid.peek().litToBoolean) {
            dut.io.downTxRsp.bits.opcode.expect(DownstreamResponseOpcode.CompAck)
            dut.io.downTxRsp.bits.tgtID.expect(8.U)
            val dbid = dut.io.downTxRsp.bits.txnID.peek().litValue
            awaitingAck should contain key dbid
            dut.io.downTxRsp.bits.traceTag.expect(awaitingAck.remove(dbid).get.B)
          }
          if (dut.io.downReq.valid.peek().litToBoolean && dut.io.downReq.ready.peek().litToBoolean) {
            val address = dut.io.downReq.bits.addr.peek().litValue
            val txn = dut.io.downReq.bits.txnID.peek().litValue
            val allowed = requests.values.toSet ++ issued.map(_._1)
            allowed should contain(address)
            dut.io.downReq.bits.opcode.expect(if (externalUnique && address == external) DownstreamOpcode.ReadUnique
              else DownstreamOpcode.ReadNotSharedDirty)
            dut.io.downReq.bits.traceTag.expect((address == external).B)
            acquires(address) += 1
            pending.enqueue((txn, address))
          }
          if (dut.io.upDat.valid.peek().litToBoolean) {
            val txn = dut.io.upDat.bits.txnID.peek().litValue
            val beat = dut.io.upDat.bits.dataID.peek().litValue.toInt
            requests should contain key txn
            delivered(txn) should not contain beat
            dut.io.upDat.bits.data.expect(bytes(requests(txn), beat).U)
            dut.io.upDat.bits.traceTag.expect(false.B)
            dut.io.upDat.bits.respErr.expect(CompactChiRespErr.NoError)
            dut.io.upDat.bits.tgtID.expect(0.U)
            delivered(txn) = delivered(txn) + beat
          }
          dut.io.upRsp.valid.expect(false.B)
          dut.io.upSnp.valid.expect(false.B)
          dut.io.downTxDat.valid.expect(false.B)
          if (dut.io.prefetchDropped.valid.peek().litToBoolean) {
            (duplicateQueued || pressure) shouldBe true
            dut.io.prefetchDropped.bits.address.expect(predicted.U)
            dut.io.prefetchDropped.bits.source.expect(prefetch.PrefetchSource.PBOP.U)
            dut.io.prefetchDropped.bits.traceTag.expect(false.B)
            duplicateDrops += 1
          }
          if (dut.io.prefetchIssued.valid.peek().litToBoolean) {
            val address = dut.io.prefetchIssued.bits.address.peek().litValue
            val source = dut.io.prefetchIssued.bits.source.peek().litValue.toInt
            val isExternal = source == prefetch.PrefetchSource.External
            if (isExternal) address shouldBe external
            else Set(predicted, blocker + 64) should contain(address)
            dut.io.prefetchIssued.bits.source.expect((if (isExternal) prefetch.PrefetchSource.External
              else prefetch.PrefetchSource.PBOP).U)
            dut.io.prefetchIssued.bits.unique.expect((isExternal && externalUnique).B)
            dut.io.prefetchIssued.bits.traceTag.expect(isExternal.B)
            issued += ((address, source, isExternal && externalUnique, isExternal))
          }
          if (dut.io.prefetchCompleted.valid.peek().litToBoolean) {
            val address = dut.io.prefetchCompleted.bits.address.peek().litValue
            val source = dut.io.prefetchCompleted.bits.prefetchSource.peek().litValue.toInt
            val tag = dut.io.prefetchCompleted.bits.traceTag.peek().litToBoolean
            issued.exists(v => v._1 == address && v._2 == source && v._4 == tag) shouldBe true
            completed should not contain ((address, source, tag))
            dut.io.prefetchCompleted.bits.denied.expect(false.B)
            completed += ((address, source, tag))
          }
          if (dut.io.prefetchTraining.valid.peek().litToBoolean) {
            val address = dut.io.prefetchTraining.bits.address.peek().litValue
            requests.values.toSet should contain(address)
            dut.io.prefetchTraining.bits.traceTag.expect(false.B)
            dut.io.prefetchTraining.bits.source.expect(0.U)
            training += 1
            triggerTrained ||= address == trigger
          }
          if (dut.io.prefetchTask.valid.peek().litToBoolean && dut.io.prefetchTask.ready.peek().litToBoolean)
            externalHandshakes += 1
          val next = returning.flatMap { case (txn,address,beat) =>
            if (!dut.io.downDat.ready.peek().litToBoolean) Some((txn,address,beat))
            else {
              if (beat == 1) awaitingAck(txn + 32) = address == external
              if (beat == 0) Some((txn,address,1)) else None
            }
          }
          dut.clock.step()
          returning = next
          if (returning.isEmpty && pending.nonEmpty) {
            val (txn,address) = pending.dequeue()
            returning = Some((txn,address,0))
          }
        }
        def driveRead(address: BigInt, txn: Int): Unit = {
          requests(BigInt(txn)) = address
          dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadOnce)
          dut.io.req.bits.addr.poke(address.U)
          dut.io.req.bits.srcID.poke(0.U)
          dut.io.req.bits.tgtID.poke(1.U)
          dut.io.req.bits.txnID.poke(txn.U)
          dut.io.req.bits.size.poke(6.U)
          dut.io.req.bits.traceTag.poke(false.B)
          dut.io.req.bits.excl.poke(false.B)
          dut.io.req.bits.wayValid.poke(false.B)
          dut.io.req.valid.poke(true.B)
        }
        def request(address: BigInt, txn: Int): Unit = {
          driveRead(address, txn)
          var wait = 0
          while (!dut.io.req.ready.peek().litToBoolean && wait < 80) { tick(); wait += 1 }
          dut.io.req.ready.expect(true.B)
          tick()
          dut.io.req.valid.poke(false.B)
        }
        def finish(txn: Int): Unit = {
          var wait = 0
          while (delivered(BigInt(txn)) != Set(0,1) && wait < 100) { tick(); wait += 1 }
          delivered(BigInt(txn)) shouldBe Set(0,1)
          for (_ <- 0 until 8) tick()
        }
        def expectOffer(address: BigInt, source: Int, unique: Boolean, tag: Boolean): Unit = {
          dut.arbitration.offer.valid.expect(true.B)
          dut.arbitration.offer.bits.address.expect(address.U)
          dut.arbitration.offer.bits.source.expect(source.U)
          dut.arbitration.offer.bits.unique.expect(unique.B)
          dut.arbitration.offer.bits.traceTag.expect(tag.B)
        }
        for (_ <- 0 until 4) tick()
        request(BigInt(0x1000),1); finish(1)
        request(BigInt(0x1040),2); finish(2)
        if (duplicateQueued || pressure) {
          // Keep the only ordinary MSHR credit in this slice occupied so the
          // external Stash is queued when PBOP subsequently predicts it.
          dut.io.downReq.ready.poke(false.B)
          request(blocker, 4)
          for (_ <- 0 until 8) tick()
        }
        request(trigger,3)
        var wait = 0
        while (!triggerTrained && wait < 60) { tick(); wait += 1 }
        triggerTrained shouldBe true
        // Expected address comes from the configured +1 offset and stimulus;
        // observe validity only to establish simultaneous actual contention.
        dut.arbitration.local.valid.expect(true.B)
        dut.arbitration.local.bits.address.expect(predicted.U)
        dut.arbitration.held.expect(false.B)
        if (held) {
          driveRead(blocker,4)
          dut.io.req.ready.expect(true.B)
          expectOffer(predicted, prefetch.PrefetchSource.PBOP, false, false)
          dut.arbitration.ready.expect(false.B)
          dut.io.prefetchIssued.valid.expect(false.B)
          tick() // Real demand wins this Slice's ingress and locks the PBOP offer.
          dut.io.req.valid.poke(false.B)
          dut.arbitration.held.expect(true.B)
        }
        dut.io.prefetchTask.bits.address.poke(external.U)
        dut.io.prefetchTask.bits.source.poke(prefetch.PrefetchSource.External.U)
        dut.io.prefetchTask.bits.unique.poke(externalUnique.B)
        dut.io.prefetchTask.bits.traceTag.poke(true.B)
        dut.io.prefetchTask.valid.poke(true.B)
        dut.arbitration.local.valid.expect(true.B)
        expectOffer(if (held) predicted else external,
          if (held) prefetch.PrefetchSource.PBOP else prefetch.PrefetchSource.External,
          !held && externalUnique, !held)
        if (held) dut.io.prefetchTask.ready.expect(false.B)
        wait = 0
        while (externalHandshakes == 0 && wait < 80) {
          if (held && !issued.exists(_._1 == predicted)) {
            expectOffer(predicted, prefetch.PrefetchSource.PBOP, false, false)
            dut.io.prefetchTask.ready.expect(false.B)
          }
          tick(); wait += 1
        }
        externalHandshakes shouldBe 1
        dut.io.prefetchTask.valid.poke(false.B)
        if (duplicateQueued || pressure) {
          dut.io.resources.requests.expect(1.U)
          dut.io.prefetchDropped.valid.expect(true.B)
          dut.io.prefetchIssued.valid.expect(false.B)
          tick()
          duplicateDrops shouldBe 1
          dut.io.resources.requests.expect(1.U)
          dut.io.downReq.ready.poke(true.B)
        }
        finish(3)
        if (held || duplicateQueued || pressure) finish(4)
        for (_ <- 0 until 80) tick()
        val contenders = issued.filter(v => v._1 == predicted || v._1 == external).map(_._1).toSeq
        contenders shouldBe (if (duplicateQueued || pressure) Seq(external)
          else if (held) Seq(predicted,external) else Seq(external,predicted))
        acquires(predicted) shouldBe (if (pressure) 0 else 1)
        acquires(external) shouldBe 1
        completed.toSet shouldBe issued.map(v => (v._1,v._2,v._4)).toSet
        completed.size shouldBe issued.size
        training shouldBe requests.size
        pending shouldBe empty
        returning shouldBe empty
        awaitingAck shouldBe empty
        for (_ <- 0 until 20) {
          tick()
          dut.io.resources.ready.expect(true.B)
          Seq(dut.io.resources.mshrs, dut.io.resources.responses, dut.io.resources.writebacks,
            dut.io.resources.requests, dut.io.resources.queues, dut.io.resources.pipeline,
            dut.io.resources.serializers, dut.io.resources.controllers, dut.io.resources.retryOwners,
            dut.io.resources.credits).foreach(_.expect(0.U))
        }
        externalHandshakes shouldBe 1
      }
    }
  }
}

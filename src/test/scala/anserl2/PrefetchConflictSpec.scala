package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class PrefetchConflictSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  for (scenario <- Seq("drop", "merge", "denied-merge", "late", "denied-late",
    "corrupt-merge", "corrupt-late", "retry-original", "retry-merge", "cancel-l1")) {
  it should s"preserve PBOP and demand identities through bounded same-address $scenario" taggedAs(FocusedTest, SlowTest) in {
    val prefetchFirst = scenario != "drop"
    val late = scenario.endsWith("late")
    val denyPrefetch = scenario.startsWith("denied")
    val corruptPrefetch = scenario.startsWith("corrupt")
    val retryPrefetch = scenario.startsWith("retry")
    val originalOnly = scenario == "retry-original"
    val cancelL1 = scenario == "cancel-l1"
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, wbbReserved = 2,
      debugObservation = corruptPrefetch)
    // Small teacher tables shorten learning; the production configuration stays unchanged.
    val cfg = prefetch.BOPParameters.pbop.copy(rrTableEntries = 8, rrTagBits = 8,
      scoreBits = 1, roundMax = 4, dQLatency = 1, offsetList = Seq(1))
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
      prefetchConfig = prefetch.PrefetchConfig(pbop = Some(cfg))))
      .withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
      dut.io.flush.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.l1Prefetch.valid.poke(false.B)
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
      val conflict = BigInt(0x10c0)
      val pending = mutable.Queue.empty[(BigInt, BigInt)]
      var returning: Option[(BigInt, BigInt, Int)] = None
      val requestAddresses = mutable.Map.empty[BigInt, BigInt]
      val downstreamAddresses = mutable.Map.empty[BigInt, BigInt]
      val delivered = mutable.Map.empty[BigInt, Set[Int]].withDefaultValue(Set.empty)
      var releaseConflict = false
      var releaseSecondConflict = !late
      val returned = mutable.Map.empty[BigInt, Set[Int]].withDefaultValue(Set.empty)
      var conflictTrainCount = 0
      var dropped = 0
      var issuedConflict = 0
      var feedbackConflict = 0
      var trainCount = 0
      var conflictAcquires = 0
      var retryOwner: Option[BigInt] = None
      var originalAcquire: Seq[BigInt] = Seq.empty
      var injectDenied = denyPrefetch
      val acks = mutable.Queue.empty[BigInt]
      var stalledData: Option[Seq[BigInt]] = None
      var dataStallCycles = 0
      def bytes(address: BigInt, beat: Int): BigInt = address ^ (BigInt(0x55aa) << (beat * 8))
      def tick(): Unit = {
        dut.io.upRspIn.valid.poke(acks.nonEmpty.B)
        acks.headOption.foreach { dbid =>
          dut.io.upRspIn.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
          dut.io.upRspIn.bits.srcID.poke(0.U)
          dut.io.upRspIn.bits.tgtID.poke(1.U)
          dut.io.upRspIn.bits.txnID.poke(dbid.U)
          dut.io.upRspIn.bits.traceTag.poke(true.B)
        }
        val ackFire = acks.nonEmpty && dut.io.upRspIn.ready.peek().litToBoolean
        val offerReturn = returning.exists { case (_, address, beat) =>
          address != conflict || beat == 0 || releaseSecondConflict
        }
        dut.io.downDat.valid.poke(offerReturn.B)
        returning.foreach { case (txn, address, beat) =>
          dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
          dut.io.downDat.bits.srcID.poke(8.U)
          dut.io.downDat.bits.tgtID.poke(1.U)
          dut.io.downDat.bits.txnID.poke(txn.U)
          dut.io.downDat.bits.dbID.poke((txn + 32).U)
          dut.io.downDat.bits.homeNID.poke(8.U)
          dut.io.downDat.bits.dataID.poke((beat * 2).U)
          dut.io.downDat.bits.resp.poke(1.U)
          dut.io.downDat.bits.respErr.poke(errorCode(address, beat).U)
          dut.io.downDat.bits.traceTag.poke(false.B)
          val value = bytes(address, beat)
          dut.io.downDat.bits.data.poke(value.U)
          dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(value).U)
          dut.io.downDat.bits.poison.poke(0.U)
        }
        if (dut.io.downReq.valid.peek().litToBoolean && dut.io.downReq.ready.peek().litToBoolean) {
          dut.io.downReq.bits.opcode.expect(DownstreamOpcode.ReadNotSharedDirty)
          val address = dut.io.downReq.bits.addr.peek().litValue
          val txn = dut.io.downReq.bits.txnID.peek().litValue
          downstreamAddresses(txn) = address
          if (address == conflict) conflictAcquires += 1
          if (retryPrefetch && address == conflict) {
            val req = dut.io.downReq.bits
            val identity = Seq(req.txnID.peek().litValue, req.srcID.peek().litValue,
              req.tgtID.peek().litValue, req.opcode.peek().litValue, req.size.peek().litValue,
              req.addr.peek().litValue, req.ns.peek().litValue, req.order.peek().litValue,
              req.memAttr.peek().litValue, req.likelyShared.peek().litValue,
              req.expCompAck.peek().litValue, req.traceTag.peek().litValue)
            if (conflictAcquires == 1) {
              req.allowRetry.expect(true.B)
              req.pCrdType.expect(0.U)
              originalAcquire = identity
              retryOwner = Some(txn)
            } else {
              conflictAcquires shouldBe 2
              identity shouldBe originalAcquire
              req.allowRetry.expect(false.B)
              req.pCrdType.expect(3.U)
              pending.enqueue((txn,address))
            }
          } else pending.enqueue((txn,address))
        }
        val returnFire = offerReturn && dut.io.downDat.ready.peek().litToBoolean
        // The late-demand window closes when the DUT receives the physical
        // data packet, not when the Home sender accepts its typed stimulus.
        if (dut.physicalRXData.valid.peek().litToBoolean &&
          dut.physicalRXData.bits.opcode.peek().litValue == DownstreamDataOpcode.CompData.litValue) {
          val txn = dut.physicalRXData.bits.txnID.peek().litValue
          val address = downstreamAddresses(txn)
          val beat = (dut.physicalRXData.bits.dataID.peek().litValue >> 1).toInt
          returned(address) = returned(address) + beat
        }
        val mergedData = dut.io.upDat.valid.peek().litToBoolean &&
          dut.io.upDat.bits.txnID.peek().litValue == 4 && prefetchFirst
        val holdData = mergedData && dataStallCycles < 6
        dut.io.upDat.ready.poke((!holdData).B)
        if (dut.io.upDat.valid.peek().litToBoolean) {
          val snapshot = Seq(dut.io.upDat.bits.txnID.peek().litValue,
            dut.io.upDat.bits.dbID.peek().litValue, dut.io.upDat.bits.dataID.peek().litValue,
            dut.io.upDat.bits.data.peek().litValue, dut.io.upDat.bits.respErr.peek().litValue,
            dut.io.upDat.bits.traceTag.peek().litValue)
          stalledData.foreach(previous => snapshot shouldBe previous)
          stalledData = if (holdData) Some(snapshot) else None
        } else stalledData shouldBe empty
        if (holdData) dataStallCycles += 1
        if (dut.io.upDat.valid.peek().litToBoolean && !holdData) {
          val txn = dut.io.upDat.bits.txnID.peek().litValue
          val beat = dut.io.upDat.bits.dataID.peek().litValue.toInt
          delivered(txn) should not contain beat
          val denied = denyPrefetch && !late && txn == 4
          dut.io.upDat.bits.data.expect((if (denied) BigInt(0) else bytes(requestAddresses(txn), beat)).U)
          val error = if (denied) CompactChiRespErr.NDERR
            else if (corruptPrefetch && txn == 4) CompactChiRespErr.DERR
            else CompactChiRespErr.NoError
          dut.io.upDat.bits.respErr.expect(error)
          dut.io.upDat.bits.traceTag.expect((prefetchFirst && txn == 4).B)
          dut.io.upDat.bits.tgtID.expect(0.U)
          delivered(txn) = delivered(txn) + beat
          if (prefetchFirst && txn == 4 && delivered(txn) == Set(0,1))
            acks.enqueue(dut.io.upDat.bits.dbID.peek().litValue)
        }
        if (dut.io.prefetchTraining.valid.peek().litToBoolean) {
          trainCount += 1
          if (prefetchFirst && dut.io.prefetchTraining.bits.address.peek().litValue == conflict) {
            conflictTrainCount += 1
            dut.io.prefetchTraining.bits.source.expect(0.U)
            val recovery = denyPrefetch && (late || !injectDenied)
            dut.io.prefetchTraining.bits.traceTag.expect((late || !recovery).B)
            dut.io.prefetchTraining.bits.prefetched.expect((!recovery).B)
            if (recovery) dut.io.prefetchTraining.bits.hit.expect(false.B)
          }
        }
        if (dut.io.prefetchDropped.valid.peek().litToBoolean) {
          dut.io.prefetchDropped.bits.address.expect(conflict.U)
          dut.io.prefetchDropped.bits.source.expect((if (cancelL1) prefetch.PrefetchSource.L1D else prefetch.PrefetchSource.PBOP).U)
          dut.io.prefetchDropped.bits.traceTag.expect(cancelL1.B)
          dut.io.prefetchIssued.valid.expect(false.B)
          dropped += 1
        }
        if (dut.io.prefetchIssued.valid.peek().litToBoolean &&
            dut.io.prefetchIssued.bits.address.peek().litValue == conflict) {
          dut.io.prefetchIssued.bits.source.expect(prefetch.PrefetchSource.PBOP.U)
          dut.io.prefetchIssued.bits.traceTag.expect(false.B)
          issuedConflict += 1
        }
        if (dut.io.prefetchCompleted.valid.peek().litToBoolean &&
            dut.io.prefetchCompleted.bits.address.peek().litValue == conflict) {
          dut.io.prefetchCompleted.bits.prefetchSource.expect(prefetch.PrefetchSource.PBOP.U)
          dut.io.prefetchCompleted.bits.traceTag.expect(false.B)
          dut.io.prefetchCompleted.bits.denied.expect(denyPrefetch.B)
          feedbackConflict += 1
        }
        val next = returning.flatMap { case (txn,address,beat) =>
          if (!returnFire) Some((txn,address,beat))
          else if (beat == 0) Some((txn,address,1)) else None
        }
        dut.clock.step()
        if (ackFire) acks.dequeue()
        returning = next
        if (returning.isEmpty && pending.headOption.exists { case (_,address) => address != conflict || releaseConflict }) {
          val (txn,address) = pending.dequeue()
          returning = Some((txn,address,0))
        }
      }
      def errorCode(address: BigInt, beat: Int): Int = {
        if (address != conflict || conflictAcquires != 1) 0
        else if (injectDenied) chi.RespErrEncodings.NDERR.litValue.toInt
        // Only the first beat is corrupt: the accumulated DERR must survive
        // a clean second beat and (for late demand) a later DataStorage read.
        else if (corruptPrefetch && beat == 0) chi.RespErrEncodings.DERR.litValue.toInt
        else 0
      }
      def request(address: BigInt, txn: Int): Unit = {
        requestAddresses(BigInt(txn)) = address
        dut.io.req.bits.opcode.poke(if (prefetchFirst && txn == 4) CompactChiOpcode.Req.ReadShared else CompactChiOpcode.Req.ReadOnce)
        dut.io.req.bits.addr.poke(address.U)
        dut.io.req.bits.srcID.poke(0.U)
        dut.io.req.bits.tgtID.poke(1.U)
        dut.io.req.bits.txnID.poke(txn.U)
        dut.io.req.bits.size.poke(6.U)
        dut.io.req.bits.traceTag.poke((prefetchFirst && txn == 4).B)
        dut.io.req.bits.excl.poke(false.B)
        dut.io.req.bits.wayValid.poke(false.B)
        dut.io.req.valid.poke(true.B)
        var wait = 0
        while (!dut.io.req.ready.peek().litToBoolean && wait < 60) { tick(); wait += 1 }
        dut.io.req.ready.expect(true.B)
        tick()
        dut.io.req.valid.poke(false.B)
      }
      def retryResponse(opcode: UInt): Unit = {
        dut.io.downRsp.bits.opcode.poke(opcode)
        dut.io.downRsp.bits.txnID.poke(retryOwner.get.U)
        dut.io.downRsp.bits.srcID.poke(8.U)
        dut.io.downRsp.bits.tgtID.poke(1.U)
        dut.io.downRsp.bits.pCrdType.poke(3.U)
        dut.io.downRsp.bits.dbID.poke(0.U)
        dut.io.downRsp.bits.resp.poke(0.U)
        dut.io.downRsp.bits.respErr.poke(0.U)
        dut.io.downRsp.bits.traceTag.poke(false.B)
        dut.io.downRsp.valid.poke(true.B)
        var wait = 0
        while (!dut.io.downRsp.ready.peek().litToBoolean && wait < 60) { tick(); wait += 1 }
        dut.io.downRsp.ready.expect(true.B)
        tick()
        dut.io.downRsp.valid.poke(false.B)
      }
      def finish(txn: Int): Unit = {
        var wait = 0
        while (delivered(BigInt(txn)) != Set(0,1) && wait < 80) { tick(); wait += 1 }
        delivered(BigInt(txn)) shouldBe Set(0,1)
        for (_ <- 0 until 8) tick()
      }
      for (_ <- 0 until 4) tick()
      request(BigInt(0x1000),1); finish(1)
      request(BigInt(0x1040),2); finish(2)
      // Drop: the demand owns D before C's PBOP prediction reaches its Slice.
      // Merge: PBOP owns D before ReadShared arrives; hold Home DAT until then.
      request(BigInt(0x1080),3)
      var wait = 0
      if (prefetchFirst) {
        while (conflictAcquires == 0 && wait < 60) { tick(); wait += 1 }
        conflictAcquires shouldBe 1
        issuedConflict shouldBe 1
      }
      if (cancelL1) {
        dut.io.l1Prefetch.valid.poke(true.B)
        dut.io.l1Prefetch.bits.addr.poke((conflict + 8).U)
        dut.io.l1Prefetch.bits.source.poke(prefetch.PrefetchSource.L1D.U)
        dut.io.l1Prefetch.bits.traceTag.poke(true.B)
        tick()
        dut.io.l1Prefetch.valid.poke(false.B)
        for (_ <- 0 until 8) tick()
        dropped shouldBe 1
        feedbackConflict shouldBe 0
      }
      if (late) {
        // The first accepted beat closes the MSHR merge window. Keep the
        // second beat absent until the late demand has entered the buffer.
        releaseConflict = true
        wait = 0
        while (returned(conflict) != Set(0) && wait < 60) { tick(); wait += 1 }
        returned(conflict) shouldBe Set(0)
        feedbackConflict shouldBe 0
      }
      if (!originalOnly) request(conflict,4)
      if (retryPrefetch) {
        retryResponse(DownstreamResponseOpcode.RetryAck)
        for (_ <- 0 until 6) {
          tick()
          conflictAcquires shouldBe 1 // cannot reissue before the matching credit
          feedbackConflict shouldBe 0
          conflictTrainCount shouldBe 0
        }
        dut.io.resources.retryOwners.expect(1.U)
        retryResponse(DownstreamResponseOpcode.PCrdGrant)
        wait = 0
        while (conflictAcquires != 2 && wait < 60) { tick(); wait += 1 }
        conflictAcquires shouldBe 2
      }
      if (late) {
        for (_ <- 0 until 8) {
          tick()
          returned(conflict) shouldBe Set(0)
          delivered(BigInt(4)) shouldBe empty
          conflictTrainCount shouldBe 0
          conflictAcquires shouldBe 1
          feedbackConflict shouldBe 0
        }
        releaseSecondConflict = true
      }
      wait = 0
      if (!prefetchFirst) {
        while (dropped == 0 && wait < 60) { tick(); wait += 1 }
        dropped shouldBe 1
        issuedConflict shouldBe 0
        feedbackConflict shouldBe 0
      }
      releaseConflict = true
      finish(3)
      if (!originalOnly) finish(4)
      for (_ <- 0 until 30) tick()
      conflictAcquires shouldBe (if (retryPrefetch || late && denyPrefetch) 2 else 1)
      issuedConflict shouldBe (if (prefetchFirst) 1 else 0)
      feedbackConflict shouldBe (if (prefetchFirst) 1 else 0)
      dropped shouldBe (if (!prefetchFirst || cancelL1) 1 else 0)
      trainCount shouldBe (if (denyPrefetch && !late || originalOnly) 3 else 4)
      if (late || retryPrefetch) conflictTrainCount shouldBe (if (originalOnly) 0 else 1)
      dataStallCycles shouldBe (if (prefetchFirst && !originalOnly) 6 else 0)
      stalledData shouldBe empty
      acks shouldBe empty
      pending shouldBe empty
      returning shouldBe empty
      if (denyPrefetch && !late) {
        // Denied merged refill must not leave an installed hit at this address.
        injectDenied = false
        request(conflict,5); finish(5)
        conflictAcquires shouldBe 2
        feedbackConflict shouldBe 1
        trainCount shouldBe 4
      }
      for (_ <- 0 until 20) {
        tick()
        dut.io.resources.ready.expect(true.B)
        Seq(dut.io.resources.mshrs, dut.io.resources.responses, dut.io.resources.writebacks,
          dut.io.resources.requests, dut.io.resources.queues, dut.io.resources.pipeline,
          dut.io.resources.serializers, dut.io.resources.controllers, dut.io.resources.retryOwners,
          dut.io.resources.credits).foreach(_.expect(0.U))
      }
      issuedConflict shouldBe (if (prefetchFirst) 1 else 0)
      feedbackConflict shouldBe (if (prefetchFirst) 1 else 0)
      if (corruptPrefetch) {
        // Observe stored bytes independently; DERR is a transaction/metadata
        // mark, not an invented ECC error or a zeroed NDERR payload.
        var stored = 0
        for (way <- 0 until p.ways) {
          dut.io.directoryWay.poke(way.U)
          val entry = dut.io.directoryEntries(3)
          if (entry.state.peek().litValue != 0 && entry.tag.peek().litValue == (conflict >> 9)) {
            dut.io.dataStorageLines(3).expect((bytes(conflict,0) | (bytes(conflict,1) << p.dataBits)).U)
            dut.io.dataStorageErrors(3).expect(false.B)
            stored += 1
          }
        }
        stored shouldBe 1
      }
    }
  }
  }
}

package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

class PrefetchConflictSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "drop a learned PBOP conflict without recording a Slice issue or feedback" in {
    val p = CacheParams(sets = 2, ways = 2, mshrCount = 2, wbbReserved = 2)
    // Small teacher tables shorten learning; the production configuration stays unchanged.
    val cfg = prefetch.BOPParameters.pbop.copy(rrTableEntries = 8, rrTagBits = 8,
      scoreBits = 1, roundMax = 4, dQLatency = 1, offsetList = Seq(1))
    test(new L2Cache(CompactChiParams(), ChiParams(), p, pbopParams = cfg))
      .withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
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
      val conflict = BigInt(0x10c0)
      val pending = mutable.Queue.empty[(BigInt, BigInt)]
      var returning: Option[(BigInt, BigInt, Int)] = None
      val requestAddresses = mutable.Map.empty[BigInt, BigInt]
      val delivered = mutable.Map.empty[BigInt, Set[Int]].withDefaultValue(Set.empty)
      var releaseConflict = false
      var dropped = 0
      var issuedConflict = 0
      var feedbackConflict = 0
      var trainCount = 0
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
          dut.io.downDat.bits.resp.poke(1.U)
          dut.io.downDat.bits.respErr.poke(0.U)
          dut.io.downDat.bits.traceTag.poke(false.B)
          dut.io.downDat.bits.data.poke(bytes(address, beat).U)
        }
        if (dut.io.downReq.valid.peek().litToBoolean) {
          dut.io.downReq.bits.opcode.expect(DownstreamOpcode.ReadNotSharedDirty)
          pending.enqueue((dut.io.downReq.bits.txnID.peek().litValue, dut.io.downReq.bits.addr.peek().litValue))
        }
        if (dut.io.upDat.valid.peek().litToBoolean) {
          val txn = dut.io.upDat.bits.txnID.peek().litValue
          val beat = dut.io.upDat.bits.dataID.peek().litValue.toInt
          delivered(txn) should not contain beat
          dut.io.upDat.bits.data.expect(bytes(requestAddresses(txn), beat).U)
          delivered(txn) = delivered(txn) + beat
        }
        if (dut.io.prefetchTraining.valid.peek().litToBoolean) trainCount += 1
        if (dut.io.prefetchDropped.valid.peek().litToBoolean) {
          dut.io.prefetchDropped.bits.address.expect(conflict.U)
          dut.io.prefetchDropped.bits.source.expect(prefetch.PrefetchSource.PBOP.U)
          dut.io.prefetchIssued.valid.expect(false.B)
          dropped += 1
        }
        if (dut.io.prefetchIssued.valid.peek().litToBoolean &&
            dut.io.prefetchIssued.bits.address.peek().litValue == conflict) issuedConflict += 1
        if (dut.io.prefetchCompleted.valid.peek().litToBoolean &&
            dut.io.prefetchCompleted.bits.address.peek().litValue == conflict) feedbackConflict += 1
        val next = returning.flatMap { case (txn,address,beat) =>
          if (!dut.io.downDat.ready.peek().litToBoolean) Some((txn,address,beat))
          else if (beat == 0) Some((txn,address,1)) else None
        }
        dut.clock.step()
        returning = next
        if (returning.isEmpty && pending.headOption.exists { case (_,address) => address != conflict || releaseConflict }) {
          val (txn,address) = pending.dequeue()
          returning = Some((txn,address,0))
        }
      }
      def request(address: BigInt, txn: Int): Unit = {
        requestAddresses(BigInt(txn)) = address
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
        var wait = 0
        while (!dut.io.req.ready.peek().litToBoolean && wait < 60) { tick(); wait += 1 }
        dut.io.req.ready.expect(true.B)
        tick()
        dut.io.req.valid.poke(false.B)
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
      // Separate slices admit these consecutive requests. D's live MSHR
      // precedes PBOP's C->D prediction; its Home DAT is intentionally held.
      request(BigInt(0x1080),3)
      request(conflict,4)
      var wait = 0
      while (dropped == 0 && wait < 60) { tick(); wait += 1 }
      dropped shouldBe 1
      issuedConflict shouldBe 0
      feedbackConflict shouldBe 0
      releaseConflict = true
      finish(3); finish(4)
      for (_ <- 0 until 30) tick()
      issuedConflict shouldBe 0
      feedbackConflict shouldBe 0
      trainCount shouldBe 4
    }
  }
}

package anserl2

import chisel3._
import chiseltest._
import chiseltest.simulator.TreadleBackendAnnotation
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

import scala.collection.mutable
import scala.util.Random

/**
  * Small top-level Treadle smoke test. It keeps every environment-side
  * Decoupled input stable until fire, models two-beat downstream refills
  * (DataID 0/2), and checks that upstream completion has exactly two data
  * beats (DataID 0/1) followed by one CompAck.
  */
class L2CacheRandomSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def hash256(x: BigInt): BigInt = {
    var h = x * BigInt("9e3779b97f4a7c15", 16) + BigInt("bf58476d1ce4e5b9", 16)
    h = (h ^ (h >> 27)) * BigInt("94d049bb133111eb", 16)
    (h ^ (h >> 31)) & ((BigInt(1) << 256) - 1)
  }

  it should "survive a bounded randomized top-level read smoke with backpressure" in {
    val rnd = new Random(42)
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32,
      mshrCount = 2, wbbReserved = 2)

    test(new L2Cache(c, d, p)).withAnnotations(Seq(TreadleBackendAnnotation)) { dut =>
      val requesterId = 2
      val homeId = 8
      val requests = mutable.Queue(
        (100, BigInt("0000000000000080", 16), CompactChiOpcode.Req.ReadOnce),
        (101, BigInt("0000000000000180", 16), CompactChiOpcode.Req.ReadShared))
      val outstanding = mutable.Map.empty[BigInt, BigInt]
      val acceptedOpcode = mutable.Map.empty[BigInt, BigInt]
      val seenBeats = mutable.Map.empty[BigInt, mutable.Set[Int]]
      val responseDbid = mutable.Map.empty[BigInt, BigInt]
      val completed = mutable.Set.empty[BigInt]
      val compAckQueue = mutable.Queue.empty[BigInt]
      val refillQueue = mutable.Queue.empty[(BigInt, BigInt)]
      var currentReq: Option[(Int, BigInt, UInt)] = None
      var refillPending: Option[(BigInt, BigInt, Int)] = None
      var requestCycles = 0
      var quietCycles = 0

      def pokeIdleInputs(): Unit = {
        dut.io.l2NodeId.poke(1.U)
        dut.io.homeNodeId.poke(2.U)
        dut.io.vaddr.poke(0.U)
        dut.io.flush.poke(false.B)
        dut.io.evt.valid.poke(false.B)
        dut.io.prefetchTask.valid.poke(false.B)
        dut.io.upDatIn.valid.poke(false.B)
        dut.io.downRsp.valid.poke(false.B)
        dut.io.downSnp.valid.poke(false.B)
        dut.io.downDat.valid.poke(refillPending.nonEmpty.B)
        dut.io.downTxRsp.ready.poke((rnd.nextInt(10) > 0).B)
        dut.io.downTxDat.ready.poke((rnd.nextInt(10) > 1).B)
        dut.io.upRsp.ready.poke((rnd.nextInt(10) > 1).B)
        dut.io.upDat.ready.poke((rnd.nextInt(10) > 1).B)
        dut.io.upSnp.ready.poke((rnd.nextInt(10) > 0).B)
        dut.io.downReq.ready.poke((rnd.nextInt(10) > 1).B)
        dut.io.upRspIn.valid.poke(compAckQueue.nonEmpty.B)
        if (compAckQueue.nonEmpty) {
          dut.io.upRspIn.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
          dut.io.upRspIn.bits.txnID.poke(compAckQueue.head.U)
          dut.io.upRspIn.bits.srcID.poke(requesterId.U)
          dut.io.upRspIn.bits.tgtID.poke(1.U)
          dut.io.upRspIn.bits.resp.poke(0.U)
          dut.io.upRspIn.bits.respErr.poke(0.U)
          dut.io.upRspIn.bits.traceTag.poke(false.B)
        }
        if (refillPending.nonEmpty) {
          val (txn, line, beat) = refillPending.get
          dut.io.downDat.bits.txnID.poke(txn.U)
          dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
          dut.io.downDat.bits.dataID.poke((beat * 2).U)
          dut.io.downDat.bits.homeNID.poke(homeId.U)
          dut.io.downDat.bits.dbID.poke((txn + 7).U)
          dut.io.downDat.bits.data.poke(hash256(line * 4 + beat).U)
          dut.io.downDat.bits.resp.poke(0.U)
          dut.io.downDat.bits.respErr.poke(0.U)
        }
      }

      def pokeRequest(): Unit = {
        if (currentReq.isEmpty && requests.nonEmpty) currentReq = Some(requests.dequeue())
        dut.io.req.valid.poke(currentReq.nonEmpty.B)
        currentReq.foreach { case (txn, addr, opcode) =>
          dut.io.req.bits.opcode.poke(opcode)
          dut.io.req.bits.addr.poke(addr.U)
          dut.io.req.bits.size.poke(5.U)
          dut.io.req.bits.srcID.poke(requesterId.U)
          dut.io.req.bits.tgtID.poke(1.U)
          dut.io.req.bits.txnID.poke(txn.U)
          dut.io.req.bits.tagAlias.poke(0.U)
          dut.io.req.bits.ns.poke(false.B)
          dut.io.req.bits.order.poke(0.U)
          dut.io.req.bits.memAttr.poke(0.U)
          dut.io.req.bits.excl.poke(false.B)
          dut.io.req.bits.expCompData.poke(true.B)
          dut.io.req.bits.expCompStash.poke(false.B)
          dut.io.req.bits.wayValid.poke(false.B)
          dut.io.req.bits.way.poke(0.U)
          dut.io.req.bits.traceTag.poke(false.B)
        }
      }

      def sampleFires(): Unit = {
        if (dut.io.req.valid.peek().litToBoolean && dut.io.req.ready.peek().litToBoolean) {
          val (txn, line, opcode) = currentReq.get
          outstanding(txn) = line
          acceptedOpcode(txn) = opcode.litValue
          currentReq = None
        }
        if (dut.io.downReq.valid.peek().litToBoolean && dut.io.downReq.ready.peek().litToBoolean) {
          val txn = dut.io.downReq.bits.txnID.peek().litValue
          val op = dut.io.downReq.bits.opcode.peek().litValue
          if (op == DownstreamOpcode.ReadNotSharedDirty.litValue ||
              op == DownstreamOpcode.ReadUnique.litValue) {
            refillQueue.enqueue((txn, dut.io.downReq.bits.addr.peek().litValue))
          }
        }
        if (refillPending.nonEmpty && dut.io.downDat.ready.peek().litToBoolean) {
          val (txn, line, beat) = refillPending.get
          if (beat == 0) refillPending = Some((txn, line, 1))
          else {
            refillPending = None
            refillQueue.dequeue()
          }
        }
        if (refillPending.isEmpty && refillQueue.nonEmpty) {
          val (txn, line) = refillQueue.head
          refillPending = Some((txn, line, 0))
        }
        if (dut.io.upDat.valid.peek().litToBoolean && dut.io.upDat.ready.peek().litToBoolean) {
          val txn = dut.io.upDat.bits.txnID.peek().litValue
          outstanding.contains(txn) shouldBe true
          val dataId = dut.io.upDat.bits.dataID.peek().litValue.toInt
          dataId should (be >= 0 and be < 2)
          val line = outstanding(txn)
          dut.io.upDat.bits.data.peek().litValue shouldBe hash256(line * 4 + dataId)
          val beats = seenBeats.getOrElseUpdate(txn, mutable.Set.empty[Int])
          beats.contains(dataId) shouldBe false
          beats += dataId
          val dbid = dut.io.upDat.bits.dbID.peek().litValue
          responseDbid.get(txn).foreach(_ shouldBe dbid)
          responseDbid.getOrElseUpdate(txn, dbid)
          if (beats == Set(0, 1)) {
            completed += txn
            if (acceptedOpcode(txn) != CompactChiOpcode.Req.ReadOnce.litValue) {
              compAckQueue.enqueue(dbid)
            }
          }
        }
        if (dut.io.upRspIn.valid.peek().litToBoolean && dut.io.upRspIn.ready.peek().litToBoolean) {
          compAckQueue.dequeue()
        }
        if (completed.size == 2 && requests.isEmpty && currentReq.isEmpty &&
            refillQueue.isEmpty && refillPending.isEmpty && compAckQueue.isEmpty) {
          quietCycles += 1
        } else quietCycles = 0
      }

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
      dut.clock.step(4)

      val maxCycles = 80
      while (requestCycles < maxCycles && quietCycles < 4) {
        pokeIdleInputs()
        pokeRequest()
        sampleFires()
        dut.clock.step()
        requestCycles += 1
      }

      withClue(s"cycles=$requestCycles completed=$completed seen=$seenBeats outstanding=$outstanding " +
        s"requests=${requests.size} current=$currentReq refill=$refillQueue pending=$refillPending " +
        s"acks=$compAckQueue") {
        completed shouldBe Set[BigInt](100, 101)
        seenBeats.values.foreach(_ shouldBe Set(0, 1))
        requestCycles should be < maxCycles
      }
    }
  }
}

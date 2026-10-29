package anserl2

import anserl2.compactchi._
import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/** CompactChiL2Adapter + L2Slice with every downstream channel exposed. */
class DownstreamSliceHarness(d: ChiParams, p: CacheParams) extends Module {
  private val c = CompactChiParams(tagAliasBits = 1)
  val io = IO(new Bundle {
    val requester = Flipped(new CompactChiRequesterIO(c, p.wayBits))
    val downReq = Decoupled(new CHITXREQFlit(d))
    val downDat = Flipped(Decoupled(new CHIDownstreamData(d)))
    val downSnp = Flipped(Decoupled(new CHISNPFlit(d)))
    val downTxRsp = Decoupled(new CHIRSPFlit(d))
    val downTxDat = Decoupled(new CHITXDATFlit(d))
    val mshrs = Output(UInt(8.W))
    val queues = Output(UInt(16.W))
  })
  val adapter = Module(new CompactChiL2Adapter(c, p))
  val slice = Module(new L2Slice(c, d, p))
  adapter.io.requester <> io.requester
  slice.io.req <> adapter.io.req
  slice.io.evt <> adapter.io.evt
  slice.io.upRspIn <> adapter.io.upRspIn
  slice.io.upDatIn <> adapter.io.upDatIn
  adapter.io.upRsp <> slice.io.upRsp
  adapter.io.upDat <> slice.io.upDat
  adapter.io.upSnp <> slice.io.upSnp
  io.downReq <> slice.io.downReq
  slice.io.downDat <> io.downDat
  slice.io.downSnp <> io.downSnp
  io.downTxRsp <> slice.io.downTxRsp
  io.downTxDat <> slice.io.downTxDat
  slice.io.downRsp.valid := false.B
  slice.io.downRsp.bits := 0.U.asTypeOf(new CHIDownstreamResp(d))
  slice.io.sliceId := 0.U
  slice.io.l2NodeId := 1.U
  slice.io.homeNodeId := 8.U
  slice.io.vaddr := 0.U
  slice.io.flush := false.B
  slice.io.prefetchTask.valid := false.B
  slice.io.prefetchTask.bits := 0.U.asTypeOf(new PrefetchReq(p))
  slice.io.prefetchTrain.ready := true.B
  slice.io.prefetchResp.ready := true.B
  slice.io.directorySet := 0.U
  slice.io.directoryWay := 0.U
  io.mshrs := slice.io.resources.mshrs
  io.queues := slice.io.resources.queues
}

class DownstreamSliceSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def run(d: ChiParams, p: CacheParams)(body: DownstreamSliceHarness => Unit): Unit =
    test(new DownstreamSliceHarness(d, p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      val up = dut.io.requester
      up.req.valid.poke(false.B)
      up.evt.valid.poke(false.B)
      up.txRsp.valid.poke(false.B)
      up.txDat.valid.poke(false.B)
      up.rxRsp.ready.poke(true.B)
      up.rxDat.ready.poke(true.B)
      up.rxSnp.ready.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.clock.step(4)
      body(dut)
    }

  private def waitFor(dut: DownstreamSliceHarness, what: String, limit: Int = 200)(cond: => Boolean): Unit = {
    var cycles = 0
    while (!cond && cycles < limit) { dut.clock.step(); cycles += 1 }
    withClue(s"$what: timeout after $cycles cycles") { cond shouldBe true }
  }

  /** ReadShared miss filled by `home`; returns the downstream CompAck seen on TXRSP. */
  private def fillShared(dut: DownstreamSliceHarness, addr: Int, txn: Int, home: Int, dbid: Int): (BigInt, BigInt) = {
    val up = dut.io.requester
    up.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
    up.req.bits.addr.poke(addr.U)
    up.req.bits.size.poke(6.U)
    up.req.bits.srcID.poke(2.U)
    up.req.bits.tgtID.poke(1.U)
    up.req.bits.txnID.poke(txn.U)
    up.req.bits.excl.poke(false.B)
    up.req.bits.expCompData.poke(true.B)
    up.req.bits.wayValid.poke(false.B)
    up.req.bits.traceTag.poke(false.B)
    up.req.valid.poke(true.B)
    waitFor(dut, "upstream req")(up.req.ready.peek().litToBoolean)
    dut.clock.step()
    up.req.valid.poke(false.B)
    // Hold TXRSP so the downstream CompAck stays visible until checked below.
    dut.io.downTxRsp.ready.poke(false.B)
    waitFor(dut, "downstream ReadNotSharedDirty")(dut.io.downReq.valid.peek().litToBoolean)
    dut.io.downReq.bits.tgtID.expect(home.U)
    val owner = dut.io.downReq.bits.txnID.peek().litValue
    dut.clock.step()
    for (dataId <- Seq(0, 2)) {
      val bytes = addr + dataId
      dut.io.downDat.bits.txnID.poke(owner.U)
      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.srcID.poke(home.U)
      dut.io.downDat.bits.tgtID.poke(1.U)
      dut.io.downDat.bits.homeNID.poke(home.U)
      dut.io.downDat.bits.dbID.poke(dbid.U)
      dut.io.downDat.bits.resp.poke(1.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      dut.io.downDat.bits.traceTag.poke(false.B)
      dut.io.downDat.bits.dataID.poke(dataId.U)
      dut.io.downDat.bits.data.poke(bytes.U)
      dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(bytes).U)
      dut.io.downDat.bits.poison.poke(0.U)
      dut.io.downDat.valid.poke(true.B)
      waitFor(dut, "downstream DAT ready")(dut.io.downDat.ready.peek().litToBoolean)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)
    }
    var upDbid = BigInt(-1)
    var ack = (BigInt(-1), BigInt(-1))
    for (_ <- 0 until 2) {
      waitFor(dut, "upstream CompData")(up.rxDat.valid.peek().litToBoolean)
      upDbid = up.rxDat.bits.dbID.peek().litValue
      dut.clock.step()
    }
    up.txRsp.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
    up.txRsp.bits.txnID.poke(upDbid.U)
    up.txRsp.bits.srcID.poke(2.U)
    up.txRsp.bits.tgtID.poke(1.U)
    up.txRsp.bits.respErr.poke(0.U)
    up.txRsp.bits.resp.poke(0.U)
    up.txRsp.bits.traceTag.poke(false.B)
    up.txRsp.valid.poke(true.B)
    waitFor(dut, "upstream CompAck")(up.txRsp.ready.peek().litToBoolean)
    dut.clock.step()
    up.txRsp.valid.poke(false.B)
    waitFor(dut, "downstream CompAck")(dut.io.downTxRsp.valid.peek().litToBoolean &&
      dut.io.downTxRsp.bits.opcode.peek().litValue == DownstreamResponseOpcode.CompAck.litValue)
    ack = (dut.io.downTxRsp.bits.tgtID.peek().litValue, dut.io.downTxRsp.bits.txnID.peek().litValue)
    dut.io.downTxRsp.ready.poke(true.B)
    dut.clock.step()
    waitFor(dut, "MSHR retire")(dut.io.mshrs.peek().litValue == 0)
    ack
  }

  it should "send CompAck to the SAM-selected Home that returned the data" taggedAs(FocusedTest, SlowTest) in {
    val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4, wbbReserved = 2)
    // Address bit 12 selects Home 20; everything else falls back to homeNodeId=8.
    val d = ChiParams(sam = Seq(SamEntry(base = 0x1000, mask = ~BigInt(0x1000) & ((BigInt(1) << 48) - 1), nodeId = 20)))
    run(d, p) { dut =>
      fillShared(dut, addr = 0x1000, txn = 3, home = 20, dbid = 41) shouldBe (BigInt(20), BigInt(41))
      fillShared(dut, addr = 0x2000, txn = 4, home = 8, dbid = 42) shouldBe (BigInt(8), BigInt(42))
    }
  }

  it should "let new Snoops fill the downstream TXRSP queue to its full depth" taggedAs(FocusedTest, SlowTest) in {
    // TXRSP queue depth = max(4, mshrCount) = 4. A Snoop to an invalid line answers on
    // TXRSP without an MSHR, so it is admitted until the queue is full (CoupledL2 blockSinkB).
    val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4, wbbReserved = 2)
    run(ChiParams(), p) { dut =>
      dut.io.downTxRsp.ready.poke(false.B)
      var accepted = 0
      var idle = 0
      while (idle < 40 && accepted < 16) {
        dut.io.downSnp.bits.opcode.poke(DownstreamSnoopOpcode.SnpShared)
        dut.io.downSnp.bits.addr.poke((BigInt(0x4000 + 0x100 * accepted) >> 3).U) // distinct sets
        dut.io.downSnp.bits.srcID.poke(8.U)
        dut.io.downSnp.bits.txnID.poke((100 + accepted).U)
        dut.io.downSnp.bits.retToSrc.poke(false.B)
        dut.io.downSnp.valid.poke(true.B)
        if (dut.io.downSnp.ready.peek().litToBoolean) { accepted += 1; idle = 0 } else idle += 1
        dut.clock.step()
      }
      dut.io.downSnp.valid.poke(false.B)
      // The copied controller has one four-entry FIFO, with no extra pipe
      // serializer slot. The pre-queue and in-flight tasks share that reservation
      // budget; RXSNP can additionally retain two accepted input flits.
      val queued = dut.io.queues.peek().litValue
      dut.io.downTxRsp.valid.expect(true.B)
      withClue(s"accepted=$accepted queued=$queued") {
        queued shouldBe BigInt(4 + 2)
        accepted shouldBe 4 + 2
      }
      dut.io.downTxRsp.ready.poke(true.B)
      var responses = Set.empty[BigInt]
      var cycles = 0
      while (responses.size < accepted && cycles < 400) {
        if (dut.io.downTxRsp.valid.peek().litToBoolean) {
          dut.io.downTxRsp.bits.opcode.expect(DownstreamResponseOpcode.SnpResp)
          responses += dut.io.downTxRsp.bits.txnID.peek().litValue
        }
        dut.clock.step()
        cycles += 1
      }
      responses shouldBe (100 until 100 + accepted).map(BigInt(_)).toSet
    }
  }

  it should "stop at the shared reservation capacity and resume without losing or repeating responses" in {
    // Reference@101b795 TXRSP: full for Snoop, full-2 for MSHR. The
    // pre-queue does not add credits to this four-slot reservation budget.
    // SPEC: IHI0050E.b §13.10.17, Tables 13-14/15: SnpShared/SnpResp = 1.
    val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4, wbbReserved = 2)
    run(ChiParams(), p) { dut =>
      dut.io.downTxRsp.ready.poke(false.B)
      var offered = 0
      def offer(): Unit = {
        dut.io.downSnp.valid.poke((offered < 12).B)
        dut.io.downSnp.bits.opcode.poke(0x01.U)
        dut.io.downSnp.bits.addr.poke((BigInt(0x4000 + offered * 0x100) >> 3).U)
        dut.io.downSnp.bits.srcID.poke(8.U)
        dut.io.downSnp.bits.txnID.poke((100 + offered).U)
        dut.io.downSnp.bits.retToSrc.poke(false.B)
      }
      for (_ <- 0 until 60) {
        offer()
        if (dut.io.downSnp.ready.peek().litToBoolean) offered += 1
        dut.clock.step()
      }
      offered shouldBe 4 + 2 // shared RSP reservations + RXSNP ingress
      dut.io.downSnp.ready.expect(false.B)
      dut.io.queues.expect(6.U)
      var received = Seq.empty[BigInt]
      for (cycle <- 0 until 160) {
        offer()
        val ready = cycle % 3 != 1
        dut.io.downTxRsp.ready.poke(ready.B)
        if (offered < 12 && dut.io.downSnp.ready.peek().litToBoolean) offered += 1
        if (ready && dut.io.downTxRsp.valid.peek().litToBoolean) {
          dut.io.downTxRsp.bits.opcode.expect(0x01.U)
          received :+= dut.io.downTxRsp.bits.txnID.peek().litValue
        }
        dut.clock.step()
      }
      offered shouldBe 12
      received shouldBe (100 until 112).map(BigInt(_))
      dut.io.queues.expect(0.U)
      dut.io.downTxRsp.valid.expect(false.B)
    }
  }

  it should "retain a direct MSHR CompAck while Snoop responses exhaust the RSP budget" in {
    val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4, wbbReserved = 2)
    run(ChiParams(), p) { dut =>
      val up = dut.io.requester
      up.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      up.req.bits.addr.poke(0x2100.U)
      up.req.bits.size.poke(6.U)
      up.req.bits.srcID.poke(2.U)
      up.req.bits.tgtID.poke(1.U)
      up.req.bits.txnID.poke(3.U)
      up.req.bits.expCompData.poke(true.B)
      up.req.bits.wayValid.poke(false.B)
      up.req.valid.poke(true.B)
      waitFor(dut, "read accepted")(up.req.ready.peek().litToBoolean)
      dut.clock.step()
      up.req.valid.poke(false.B)
      waitFor(dut, "read issued")(dut.io.downReq.valid.peek().litToBoolean)
      val owner = dut.io.downReq.bits.txnID.peek().litValue
      dut.clock.step()
      dut.io.downTxRsp.ready.poke(false.B)
      var offered = 0
      for (_ <- 0 until 60) {
        dut.io.downSnp.valid.poke(true.B)
        dut.io.downSnp.bits.opcode.poke(0x01.U)
        dut.io.downSnp.bits.addr.poke((BigInt(0x4000 + offered * 0x100) >> 3).U)
        dut.io.downSnp.bits.srcID.poke(8.U)
        dut.io.downSnp.bits.txnID.poke((100 + offered).U)
        dut.io.downSnp.bits.retToSrc.poke(false.B)
        if (dut.io.downSnp.ready.peek().litToBoolean) offered += 1
        dut.clock.step()
      }
      offered shouldBe 6
      dut.io.downSnp.valid.poke(false.B)
      var upBeats = Seq.empty[BigInt]
      var dbid = BigInt(-1)
      var seen = Seq.empty[(BigInt, BigInt)]
      def tick(): Unit = {
        if (up.rxDat.valid.peek().litToBoolean) {
          upBeats :+= up.rxDat.bits.dataID.peek().litValue
          dbid = up.rxDat.bits.dbID.peek().litValue
        }
        if (dut.io.downTxRsp.valid.peek().litToBoolean && dut.io.downTxRsp.ready.peek().litToBoolean) {
          dut.io.downTxRsp.bits.srcID.expect(1.U)
          dut.io.downTxRsp.bits.tgtID.expect(8.U)
          seen :+= ((dut.io.downTxRsp.bits.opcode.peek().litValue, dut.io.downTxRsp.bits.txnID.peek().litValue))
        }
        dut.clock.step()
      }
      // SPEC: IHI0050E.b §13.10.17, Tables 13-14/16: CompData = 4,
      // CompAck = 2. The CompAck must retain the returned Home/DBID context.
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(4.U)
      dut.io.downDat.bits.txnID.poke(owner.U)
      dut.io.downDat.bits.srcID.poke(8.U)
      dut.io.downDat.bits.tgtID.poke(1.U)
      dut.io.downDat.bits.homeNID.poke(8.U)
      dut.io.downDat.bits.dbID.poke(41.U)
      dut.io.downDat.bits.resp.poke(1.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      dut.io.downDat.bits.poison.poke(0.U)
      for (id <- Seq(0, 2)) {
        dut.io.downDat.bits.dataID.poke(id.U)
        dut.io.downDat.bits.data.poke((1000 + id).U)
        dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(1000 + id).U)
        tick()
      }
      dut.io.downDat.valid.poke(false.B)
      for (_ <- 0 until 20) tick()
      for (cycle <- 0 until 100) {
        dut.io.downTxRsp.ready.poke((cycle % 4 != 1).B)
        tick()
      }
      seen.filter(_._1 == 1).map(_._2) shouldBe (100 until 106).map(BigInt(_))
      seen.filter(_._1 == 2) shouldBe Seq((BigInt(2), BigInt(41)))
      seen.size shouldBe 7
      upBeats.sorted shouldBe Seq(BigInt(0), BigInt(1))
      up.txRsp.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
      up.txRsp.bits.txnID.poke(dbid.U)
      up.txRsp.bits.srcID.poke(2.U)
      up.txRsp.bits.tgtID.poke(1.U)
      up.txRsp.valid.poke(true.B)
      waitFor(dut, "upstream CompAck accepted")(up.txRsp.ready.peek().litToBoolean)
      dut.clock.step()
      up.txRsp.valid.poke(false.B)
      waitFor(dut, "read owner retired")(dut.io.mshrs.peek().litValue == 0)
    }
  }

  it should "bound cached Snoop data reservations and drain every 64B response once" in {
    // Reference TXDAT has one active 64B serializer plus a four-entry task
    // reservation budget. RXSNP can hold two additional unprocessed flits.
    // SPEC: IHI0050E.b §13.10.17/49/50: SnpRespData, CCID and DataID.
    val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4, wbbReserved = 2)
    run(ChiParams(), p) { dut =>
      val up = dut.io.requester
      up.req.bits.opcode.poke(CompactChiOpcode.Req.ReadOnce)
      up.req.bits.addr.poke(0x1000.U)
      up.req.bits.size.poke(6.U)
      up.req.bits.srcID.poke(2.U)
      up.req.bits.tgtID.poke(1.U)
      up.req.bits.txnID.poke(3.U)
      up.req.bits.expCompData.poke(true.B)
      up.req.bits.wayValid.poke(false.B)
      up.req.valid.poke(true.B)
      waitFor(dut, "ReadOnce accepted")(up.req.ready.peek().litToBoolean)
      dut.clock.step()
      up.req.valid.poke(false.B)
      waitFor(dut, "ReadOnce issued")(dut.io.downReq.valid.peek().litToBoolean)
      val owner = dut.io.downReq.bits.txnID.peek().litValue
      dut.clock.step()
      var refillBeats = Seq.empty[BigInt]
      def fillTick(): Unit = {
        if (up.rxDat.valid.peek().litToBoolean) refillBeats :+= up.rxDat.bits.dataID.peek().litValue
        dut.clock.step()
      }
      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(4.U)
      dut.io.downDat.bits.txnID.poke(owner.U)
      dut.io.downDat.bits.srcID.poke(8.U)
      dut.io.downDat.bits.tgtID.poke(1.U)
      dut.io.downDat.bits.homeNID.poke(8.U)
      dut.io.downDat.bits.dbID.poke(41.U)
      dut.io.downDat.bits.resp.poke(1.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      dut.io.downDat.bits.be.poke("hffffffff".U)
      dut.io.downDat.bits.poison.poke(0.U)
      for (id <- Seq(0, 2)) {
        dut.io.downDat.bits.dataID.poke(id.U)
        dut.io.downDat.bits.data.poke((0x1000 + id).U)
        dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(0x1000 + id).U)
        fillTick()
      }
      dut.io.downDat.valid.poke(false.B)
      var cycles = 0
      while ((refillBeats.size < 2 || dut.io.mshrs.peek().litValue != 0) && cycles < 200) {
        fillTick()
        cycles += 1
      }
      refillBeats.sorted shouldBe Seq(BigInt(0), BigInt(1))
      dut.io.mshrs.expect(0.U)
      dut.clock.step(4)
      dut.io.downTxDat.ready.poke(false.B)
      var offered = 0
      def offer(): Unit = {
        dut.io.downSnp.valid.poke((offered < 12).B)
        dut.io.downSnp.bits.opcode.poke(1.U)
        dut.io.downSnp.bits.addr.poke((0x1000 >> 3).U)
        dut.io.downSnp.bits.srcID.poke(8.U)
        dut.io.downSnp.bits.txnID.poke((100 + offered).U)
        dut.io.downSnp.bits.retToSrc.poke(true.B)
      }
      for (_ <- 0 until 100) {
        offer()
        if (dut.io.downSnp.ready.peek().litToBoolean) offered += 1
        dut.clock.step()
      }
      offered shouldBe 1 + 4 + 2
      dut.io.downSnp.ready.expect(false.B)
      var data = Seq.empty[(BigInt, BigInt, BigInt)]
      for (cycle <- 0 until 240) {
        offer()
        val ready = cycle % 3 != 1
        dut.io.downTxDat.ready.poke(ready.B)
        if (offered < 12 && dut.io.downSnp.ready.peek().litToBoolean) offered += 1
        if (ready && dut.io.downTxDat.valid.peek().litToBoolean) {
          dut.io.downTxDat.bits.opcode.expect(1.U)
          dut.io.downTxDat.bits.srcID.expect(1.U)
          dut.io.downTxDat.bits.tgtID.expect(8.U)
          data :+= ((dut.io.downTxDat.bits.txnID.peek().litValue,
            dut.io.downTxDat.bits.dataID.peek().litValue, dut.io.downTxDat.bits.data.peek().litValue))
        }
        dut.clock.step()
      }
      offered shouldBe 12
      data shouldBe (100 until 112).flatMap(id => Seq(
        (BigInt(id), BigInt(0), BigInt(0x1000)), (BigInt(id), BigInt(2), BigInt(0x1002))))
      dut.io.queues.expect(0.U)
      dut.io.downTxDat.valid.expect(false.B)
    }
  }

  it should "let forwarded-Snoop DCT replays use the reserved DCT queue slots" taggedAs(FocusedTest, SlowTest) in {
    // DCT queue depth = max(4, mshrCount) = 4. New DCT Snoops block at depth-2;
    // MSHR replays of forwarded Snoops must be admitted up to the full depth.
    // wbbReserved=4 gives every MSHR its own upstream Snoop slot.
    val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4, wbbReserved = 4)
    val d = ChiParams()
    run(d, p) { dut =>
      val up = dut.io.requester
      val lines = Seq(0x1000, 0x1100, 0x1200, 0x1300) // distinct sets in Slice 0
      for ((addr, i) <- lines.zipWithIndex) fillShared(dut, addr, txn = 10 + i, home = 8, dbid = 50 + i)

      // Stall downstream DAT so every DCT CompData has to wait in the DCT path.
      dut.io.downTxDat.ready.poke(false.B)
      // A clean line with an upstream client: each Snoop allocates an MSHR, probes upstream
      // and waits there, so all four are admitted before any DCT replay exists.
      for ((addr, i) <- lines.zipWithIndex) {
        dut.io.downSnp.bits.opcode.poke(DownstreamSnoopOpcode.SnpSharedFwd)
        dut.io.downSnp.bits.addr.poke((BigInt(addr) >> 3).U)
        dut.io.downSnp.bits.srcID.poke(8.U)
        dut.io.downSnp.bits.txnID.poke((20 + i).U)
        dut.io.downSnp.bits.fwdNID.poke(30.U)
        dut.io.downSnp.bits.fwdTxnID.poke((60 + i).U)
        dut.io.downSnp.bits.retToSrc.poke(false.B)
        dut.io.downSnp.valid.poke(true.B)
        waitFor(dut, s"downstream Snoop $i accepted")(dut.io.downSnp.ready.peek().litToBoolean)
        dut.clock.step()
        dut.io.downSnp.valid.poke(false.B)
      }
      waitFor(dut, "four Snoop MSHRs")(dut.io.mshrs.peek().litValue == 4)

      // Release the upstream probes one at a time; the MSHRs then replay their DCT.
      for (i <- lines.indices) {
        waitFor(dut, s"upstream Snoop $i")(up.rxSnp.valid.peek().litToBoolean)
        val snpTxn = up.rxSnp.bits.txnID.peek().litValue
        up.rxSnp.ready.poke(true.B)
        dut.clock.step()
        up.rxSnp.ready.poke(false.B)
        up.txRsp.bits.opcode.poke(CompactChiOpcode.Rsp.SnpResp)
        up.txRsp.bits.txnID.poke(snpTxn.U)
        up.txRsp.bits.srcID.poke(2.U)
        up.txRsp.bits.tgtID.poke(1.U)
        up.txRsp.bits.resp.poke(0.U)
        up.txRsp.bits.respErr.poke(0.U)
        up.txRsp.valid.poke(true.B)
        waitFor(dut, "upstream SnpResp")(up.txRsp.ready.peek().litToBoolean)
        dut.clock.step()
        up.txRsp.valid.poke(false.B)
      }

      // With TXDAT still stalled, one DCT sits in the serializer and three in the queue.
      // A replay reservation at depth-2 would leave MSHRs stuck here.
      waitFor(dut, "all DCT replays admitted with TXDAT stalled")(dut.io.mshrs.peek().litValue == 0)
      for (_ <- 0 until 10) {
        dut.io.downTxDat.valid.expect(true.B)
        dut.clock.step()
      }

      dut.io.downTxDat.ready.poke(true.B)
      var dct = Map.empty[BigInt, Int]
      var cycles = 0
      while (dct.values.sum < 8 && cycles < 100) {
        if (dut.io.downTxDat.valid.peek().litToBoolean) {
          dut.io.downTxDat.bits.opcode.expect(DownstreamDataOpcode.CompData)
          dut.io.downTxDat.bits.tgtID.expect(30.U)
          val t = dut.io.downTxDat.bits.txnID.peek().litValue
          dct = dct.updated(t, dct.getOrElse(t, 0) + 1)
        }
        dut.clock.step()
        cycles += 1
      }
      dct shouldBe (60 until 64).map(t => BigInt(t) -> 2).toMap
      dut.io.downTxDat.valid.expect(false.B)
    }
  }
}

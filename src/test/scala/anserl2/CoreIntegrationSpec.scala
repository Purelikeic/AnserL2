package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/** Minimal Core <-> L2Cache <-> Home closed loop from the Core integration contract:
  * every sideband tied off, first request only after the reset scan. */
class CoreIntegrationSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "L2Cache Core integration"

  private val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, wbbReserved = 2)
  private val l2 = 1
  private val core = 2
  private val home = 8

  private def run(body: L2CacheCreditHarness => Unit): Unit =
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      dut.io.l2NodeId.poke(l2.U)
      dut.io.homeNodeId.poke(home.U)
      dut.io.flush.poke(false.B)
      dut.io.vaddr.poke(0.U)
      dut.io.directorySet.poke(0.U)
      dut.io.directoryWay.poke(0.U)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      // Core DAT ready only while coreData collects, so no beat slips past the checks.
      dut.io.upDat.ready.poke(false.B)
      dut.io.upSnp.ready.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      waitFor(dut, "reset scan", 2000)(dut.io.resources.ready.peek().litToBoolean)
      body(dut)
    }

  private def waitFor(dut: L2CacheCreditHarness, what: String, limit: Int = 300)(cond: => Boolean): Unit = {
    var cycles = 0
    while (!cond && cycles < limit) { dut.clock.step(); cycles += 1 }
    withClue(s"$what: timeout after $cycles cycles: ") { cond shouldBe true }
  }

  private def request(dut: L2CacheCreditHarness, opcode: UInt, addr: BigInt, txn: Int): Unit = {
    val r = dut.io.req.bits
    r.opcode.poke(opcode)
    r.addr.poke(addr.U)
    r.size.poke(6.U)
    r.srcID.poke(core.U)
    r.tgtID.poke(l2.U)
    r.txnID.poke(txn.U)
    r.tagAlias.poke(0.U)
    r.ns.poke(false.B)
    r.order.poke(0.U)
    r.memAttr.poke(0.U)
    r.excl.poke(false.B)
    r.expCompData.poke(true.B)
    r.expCompStash.poke(false.B)
    r.wayValid.poke(false.B)
    r.way.poke(0.U)
    r.traceTag.poke(false.B)
    dut.io.req.valid.poke(true.B)
    waitFor(dut, s"req $txn ready")(dut.io.req.ready.peek().litToBoolean)
    dut.clock.step()
    dut.io.req.valid.poke(false.B)
  }

  /** Home side of a read: wait for the TXREQ, check it, answer with two CompData beats. */
  private def homeRead(dut: L2CacheCreditHarness, opcode: UInt, addr: BigInt, words: Seq[BigInt],
                       resp: Int, dbid: Int): Unit = {
    waitFor(dut, "downstream read")(dut.io.downReq.valid.peek().litToBoolean)
    val q = dut.io.downReq.bits
    q.opcode.expect(opcode)
    q.addr.expect(addr.U)
    q.srcID.expect(l2.U)
    q.tgtID.expect(home.U)
    val txn = q.txnID.peek().litValue
    dut.clock.step()
    for (beat <- 0 until 2) {
      val b = dut.io.downDat.bits
      b.opcode.poke(DownstreamDataOpcode.CompData)
      b.txnID.poke(txn.U)
      b.srcID.poke(home.U)
      b.tgtID.poke(l2.U)
      b.homeNID.poke(home.U)
      b.dbID.poke(dbid.U)
      b.resp.poke(resp.U)
      b.respErr.poke(0.U)
      b.traceTag.poke(false.B)
      b.dataID.poke((beat * 2).U)
      b.data.poke(words(beat).U)
      b.dataCheck.poke(ChiTestIntegrity.oddParity(words(beat)).U)
      b.poison.poke(0.U)
      dut.io.downDat.valid.poke(true.B)
      waitFor(dut, s"downDat beat $beat ready")(dut.io.downDat.ready.peek().litToBoolean)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)
    }
  }

  /** Core side: collect both CompData beats; returns their DBID. */
  private def coreData(dut: L2CacheCreditHarness, txn: Int, words: Seq[BigInt], resp: Int,
                       sawDownAck: () => Unit = () => ()): BigInt = {
    var dbids = Seq.empty[BigInt]
    for (beat <- 0 until 2) {
      waitFor(dut, s"Core CompData $txn beat $beat") {
        sawDownAck()
        dut.io.upDat.valid.peek().litToBoolean
      }
      val d = dut.io.upDat.bits
      withClue(s"txn $txn beat $beat: ") { d.txnID.peek().litValue shouldBe txn }
      d.opcode.expect(CompactChiOpcode.Dat.CompData)
      d.srcID.expect(l2.U)
      d.tgtID.expect(core.U)
      d.resp.expect(resp.U)
      d.respErr.expect(0.U)
      d.dataID.expect(beat.U)
      d.data.expect(words(beat).U)
      dbids :+= d.dbID.peek().litValue
      sawDownAck()
      dut.io.upDat.ready.poke(true.B)
      dut.clock.step()
      dut.io.upDat.ready.poke(false.B)
    }
    dbids.distinct.size shouldBe 1
    dbids.head
  }

  private def coreRsp(dut: L2CacheCreditHarness, opcode: UInt, txn: BigInt, resp: Int = 0): Unit = {
    val r = dut.io.upRspIn.bits
    r.opcode.poke(opcode)
    r.txnID.poke(txn.U)
    r.srcID.poke(core.U)
    r.tgtID.poke(l2.U)
    r.respErr.poke(0.U)
    r.resp.poke(resp.U)
    r.traceTag.poke(false.B)
    dut.io.upRspIn.valid.poke(true.B)
    waitFor(dut, s"Core RSP $txn ready")(dut.io.upRspIn.ready.peek().litToBoolean)
    dut.clock.step()
    dut.io.upRspIn.valid.poke(false.B)
  }

  it should "close ReadShared, SnpUnique and MMIO loops between Core and Home" taggedAs(SlowTest) in {
    run { dut =>
      val addr = BigInt(0x1000)
      val words = Seq(BigInt(0x1111), (BigInt(1) << 250) + 0x2222)

      // 1. ReadShared miss: Home CompData -> Core CompData -> CompAck on both sides.
      request(dut, CompactChiOpcode.Req.ReadShared, addr, 5)
      homeRead(dut, DownstreamOpcode.ReadNotSharedDirty, addr, words, resp = 1, dbid = 33)
      var downAck = false
      val checkDownAck = () => {
        if (dut.io.downTxRsp.valid.peek().litToBoolean) {
          val r = dut.io.downTxRsp.bits
          r.opcode.expect(DownstreamResponseOpcode.CompAck)
          r.srcID.expect(l2.U)
          r.tgtID.expect(home.U)
          r.txnID.expect(33.U)
          downAck = true
        }
      }
      val dbid = coreData(dut, 5, words, resp = 1, checkDownAck)
      // As CoupledL2 GrantBuffer: the MSHR retires after CompData; only the DBID
      // response context stays live until the Core CompAck.
      waitFor(dut, "MSHR retires before CompAck") {
        checkDownAck()
        dut.io.resources.mshrs.peek().litValue == 0
      }
      downAck shouldBe true
      dut.io.resources.responses.expect(1.U)

      // 2. Home SnpUnique -> Core SnpToInvalid -> Core SnpResp -> Home SnpResp(I).
      // The Snoop to the Core is held until the Core CompAck closes the read.
      val s = dut.io.downSnp.bits
      s.opcode.poke(DownstreamSnoopOpcode.SnpUnique)
      s.addr.poke((addr >> 3).U)
      s.txnID.poke(70.U)
      s.srcID.poke(home.U)
      s.fwdNID.poke(0.U)
      s.fwdTxnID.poke(0.U)
      s.retToSrc.poke(false.B)
      s.ns.poke(false.B)
      s.traceTag.poke(false.B)
      dut.io.downSnp.valid.poke(true.B)
      waitFor(dut, "SnpUnique ready")(dut.io.downSnp.ready.peek().litToBoolean)
      dut.clock.step()
      dut.io.downSnp.valid.poke(false.B)
      for (_ <- 0 until 20) {
        dut.io.upSnp.valid.expect(false.B)
        dut.io.downTxRsp.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.resources.responses.expect(1.U)
      coreRsp(dut, CompactChiOpcode.Rsp.CompAck, dbid)
      dut.io.resources.responses.expect(0.U)
      dut.io.upRsp.valid.expect(false.B)
      waitFor(dut, "Core Snoop")(dut.io.upSnp.valid.peek().litToBoolean)
      val u = dut.io.upSnp.bits
      u.opcode.expect(CompactChiOpcode.Snp.SnpToInvalid)
      u.addr.expect((addr >> 3).U)
      u.srcID.expect(l2.U)
      u.tgtID.expect(core.U)
      val snpTxn = u.txnID.peek().litValue
      dut.io.upSnp.ready.poke(true.B)
      dut.clock.step()
      dut.io.upSnp.ready.poke(false.B)
      for (_ <- 0 until 8) {
        dut.io.downTxRsp.valid.expect(false.B) // Home waits for the Core answer
        dut.clock.step()
      }
      coreRsp(dut, CompactChiOpcode.Rsp.SnpResp, snpTxn, resp = 0)
      waitFor(dut, "Home SnpResp")(dut.io.downTxRsp.valid.peek().litToBoolean)
      val h = dut.io.downTxRsp.bits
      h.opcode.expect(DownstreamResponseOpcode.SnpResp)
      h.txnID.expect(70.U)
      h.srcID.expect(l2.U)
      h.tgtID.expect(home.U)
      h.resp.expect(0.U)
      dut.clock.step()
      waitFor(dut, "Snoop MSHR release")(dut.io.resources.mshrs.peek().litValue == 0)
      dut.io.downTxDat.valid.expect(false.B)

      // The line is gone: a ReadOnce goes back to Home and needs no Core CompAck.
      request(dut, CompactChiOpcode.Req.ReadOnce, addr, 6)
      homeRead(dut, DownstreamOpcode.ReadNotSharedDirty, addr, words, resp = 1, dbid = 34)
      coreData(dut, 6, words, resp = 0)
      waitFor(dut, "ReadOnce retires without Core CompAck")(dut.io.resources.mshrs.peek().litValue == 0)

      // 3. MMIO ReadNoSnp bypasses the Slices: Device MemAttr, no CompAck either side.
      val mmio = BigInt("80000000", 16)
      request(dut, CompactChiOpcode.Req.ReadNoSnp, mmio, 7)
      waitFor(dut, "MMIO ReadNoSnp")(dut.io.downReq.valid.peek().litToBoolean)
      dut.io.downReq.bits.opcode.expect(DownstreamOpcode.ReadNoSnp)
      dut.io.downReq.bits.memAttr.allocate.expect(false.B)
      dut.io.downReq.bits.memAttr.cacheable.expect(false.B)
      dut.io.downReq.bits.memAttr.device.expect(true.B)
      dut.io.downReq.bits.memAttr.ewa.expect(false.B)
      dut.io.downReq.bits.expCompAck.expect(false.B)
      dut.io.downReq.bits.order.expect(0.U)
      dut.io.downReq.bits.tgtID.expect(home.U)
      val mtxn = dut.io.downReq.bits.txnID.peek().litValue
      dut.clock.step()
      for (beat <- 0 until 2) {
        val b = dut.io.downDat.bits
        b.opcode.poke(DownstreamDataOpcode.CompData)
        b.txnID.poke(mtxn.U)
        b.srcID.poke(home.U)
        b.tgtID.poke(l2.U)
        b.resp.poke(0.U) // CompData_I
        b.respErr.poke(0.U)
        b.dataID.poke((beat * 2).U)
        b.data.poke(words(beat).U)
        b.dataCheck.poke(ChiTestIntegrity.oddParity(words(beat)).U)
        b.poison.poke(0.U)
        dut.io.downDat.valid.poke(true.B)
        waitFor(dut, s"MMIO data beat $beat")(dut.io.downDat.ready.peek().litToBoolean)
        dut.clock.step()
        dut.io.downDat.valid.poke(false.B)
        // MMIOBridge holds one beat: forward it to the Core before the next one.
        waitFor(dut, s"Core MMIO beat $beat")(dut.io.upDat.valid.peek().litToBoolean)
        val u = dut.io.upDat.bits
        u.opcode.expect(CompactChiOpcode.Dat.CompData)
        u.txnID.expect(7.U)
        u.srcID.expect(l2.U)
        u.tgtID.expect(core.U)
        u.resp.expect(0.U)
        u.dataID.expect(beat.U)
        u.data.expect(words(beat).U)
        dut.io.upDat.ready.poke(true.B)
        dut.clock.step()
        dut.io.upDat.ready.poke(false.B)
      }
      for (_ <- 0 until 30) {
        dut.io.downTxRsp.valid.expect(false.B)
        dut.io.downReq.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.resources.mshrs.expect(0.U)
    }
  }

  it should "reject an unsupported Core opcode at the boundary" taggedAs(SlowTest) in {
    assertThrows[ChiselAssertionError] {
      run { dut =>
        val r = dut.io.req.bits
        r.opcode.poke(CompactChiOpcode.Req.WriteUniquePtl)
        r.addr.poke(0x1000.U)
        r.size.poke(6.U)
        r.srcID.poke(core.U)
        r.tgtID.poke(l2.U)
        r.txnID.poke(9.U)
        r.order.poke(0.U)
        r.excl.poke(false.B)
        r.ns.poke(false.B)
        dut.io.req.valid.poke(true.B)
        dut.io.req.ready.expect(false.B)
        dut.clock.step()
      }
    }
  }
}

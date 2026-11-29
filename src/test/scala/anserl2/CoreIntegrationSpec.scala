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

  private def run(body: L2CacheCreditHarness => Unit, aliasBits: Int = 1,
                  writableRequesters: Set[Int] = Set.empty): Unit =
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = aliasBits), ChiParams(),
      p.copy(aliasBits = aliasBits, writableRequesters = writableRequesters,
        debugObservation = writableRequesters.nonEmpty))).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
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

  private def request(dut: L2CacheCreditHarness, opcode: UInt, addr: BigInt, txn: Int,
                      alias: Int = 0): Unit = {
    val r = dut.io.req.bits
    r.opcode.poke(opcode)
    r.addr.poke(addr.U)
    r.size.poke(6.U)
    r.srcID.poke(core.U)
    r.tgtID.poke(l2.U)
    r.txnID.poke(txn.U)
    r.tagAlias.poke(alias.U)
    r.ns.poke(false.B)
    r.order.poke(0.U)
    r.memAttr.poke(0.U)
    r.excl.poke(false.B)
    r.expCompData.poke((opcode != CompactChiOpcode.Req.StashShared).B)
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
                       resp: Int, dbid: Int, secondResp: Option[Int] = None,
                       upperFirst: Boolean = false, beatGap: Int = 0): Unit = {
    waitFor(dut, "downstream read")(dut.io.downReq.valid.peek().litToBoolean)
    val q = dut.io.downReq.bits
    q.opcode.expect(opcode)
    q.addr.expect(addr.U)
    q.srcID.expect(l2.U)
    q.tgtID.expect(home.U)
    val txn = q.txnID.peek().litValue
    dut.clock.step()
    for (beat <- (if (upperFirst) Seq(1, 0) else Seq(0, 1))) {
      val b = dut.io.downDat.bits
      b.opcode.poke(DownstreamDataOpcode.CompData)
      b.txnID.poke(txn.U)
      b.srcID.poke(home.U)
      b.tgtID.poke(l2.U)
      b.homeNID.poke(home.U)
      b.dbID.poke(dbid.U)
      b.resp.poke((if (beat == 0) resp else secondResp.getOrElse(resp)).U)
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
      if (beatGap > 0 && beat == (if (upperFirst) 1 else 0)) { dut.clock.step(beatGap) }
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

  for ((first, second, writable, expected) <- Seq((2, 2, true, 2), (1, 1, true, 1),
    (2, 1, true, 1), (2, 2, false, 1))) {
    it should s"grant state $expected on a stash hit with lower states $first/$second and writable=$writable" in {
      run({ dut =>
        val addr = BigInt(0x1000)
        val words = Seq(BigInt(0x1234), BigInt(0x5678))
        request(dut, CompactChiOpcode.Req.StashShared, addr, 5)
        homeRead(dut, DownstreamOpcode.ReadNotSharedDirty, addr, words, first, dbid = 33, secondResp = Some(second))
        waitFor(dut, "stash drained")(dut.io.resources.mshrs.peek().litValue == 0)
        val entry = dut.io.directoryEntries(0)
        dut.io.directorySet.poke(p.setOf(addr).U)
        val way = (0 until p.ways).find { index =>
          dut.io.directoryWay.poke(index.U)
          entry.tag.peek().litValue == p.tagOf(addr) && entry.state.peek().litValue != CacheState.I.litValue
        }.getOrElse(fail("stash refill was not installed"))
        dut.io.directoryWay.poke(way.U)
        entry.client.expect(false.B)
        dut.io.downReq.ready.poke(false.B)
        request(dut, CompactChiOpcode.Req.ReadShared, addr, 6)
        val dbid = coreData(dut, 6, words, expected)
        entry.client.expect(true.B)
        entry.clientID.expect(core.U)
        entry.clientState.expect(expected.U)
        dut.io.downReq.valid.expect(false.B)
        coreRsp(dut, CompactChiOpcode.Rsp.CompAck, dbid)
        dut.io.resources.responses.expect(0.U)
      }, writableRequesters = if (writable) Set(core) else Set(core + 1))
    }
  }

  for ((first, second, writable, early, expected) <- Seq(
    (2, 2, true, false, 2), (1, 1, true, false, 1), (2, 1, true, false, 1),
    (2, 2, false, false, 1), (2, 2, true, true, 2), (2, 1, true, true, 1),
    (1, 1, true, true, 1), (2, 2, false, true, 1))) {
    it should s"grant $expected on a ReadShared miss with lower states $first/$second, writable=$writable and early=$early" in {
      run({ dut =>
        val addr = BigInt(0x1000)
        val words = Seq(BigInt(0x1234), BigInt(1) << 250)
        request(dut, CompactChiOpcode.Req.ReadShared, addr, 5, alias = 1)
        homeRead(dut, DownstreamOpcode.ReadNotSharedDirty, addr, words, first, dbid = 33,
          secondResp = Some(second), upperFirst = !early, beatGap = if (early) 24 else 0)
        val dbid = coreData(dut, 5, words, expected)
        coreRsp(dut, CompactChiOpcode.Rsp.CompAck, dbid)
        waitFor(dut, "refill drained")(dut.io.resources.mshrs.peek().litValue == 0)
        val entry = dut.io.directoryEntries(0)
        dut.io.directorySet.poke(p.setOf(addr).U)
        val way = (0 until p.ways).find { index =>
          dut.io.directoryWay.poke(index.U)
          entry.tag.peek().litValue == p.tagOf(addr) && entry.state.peek().litValue != CacheState.I.litValue
        }.getOrElse(fail("demand refill was not installed"))
        dut.io.directoryWay.poke(way.U)
        entry.state.expect(expected.U)
        entry.client.expect(true.B)
        entry.clientID.expect(core.U)
        entry.clientState.expect(expected.U)
        dut.io.resources.responses.expect(0.U)
      }, writableRequesters = if (writable) Set(core) else Set(core + 1))
    }
  }

  it should "retain writable permission after a clean split read" in {
    run({ dut =>
      val addr = BigInt(0x1000)
      val words = Seq(BigInt("0123456789abcdef", 16), BigInt(1) << 223)
      request(dut, CompactChiOpcode.Req.ReadShared, addr, 5, alias = 1)
      homeRead(dut, DownstreamOpcode.ReadNotSharedDirty, addr, words, resp = 2, dbid = 33, beatGap = 8)
      val readDbid = coreData(dut, 5, words, 2)
      coreRsp(dut, CompactChiOpcode.Rsp.CompAck, readDbid)
      waitFor(dut, "permission transactions drained")(dut.io.resources.mshrs.peek().litValue == 0)
      dut.io.resources.responses.expect(0.U)
      dut.io.directorySet.poke(p.setOf(addr).U)
      val entry = dut.io.directoryEntries(0)
      val way = (0 until p.ways).find { index =>
        dut.io.directoryWay.poke(index.U)
        entry.tag.peek().litValue == p.tagOf(addr) && entry.state.peek().litValue != 0
      }.getOrElse(fail("line not installed"))
      dut.io.directoryWay.poke(way.U)
      entry.client.expect(true.B); entry.clientID.expect(core.U); entry.clientState.expect(2.U)
    }, writableRequesters = Set(core))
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

  for (ownerAlias <- 1 to 3) {
    it should s"recall owner alias $ownerAlias before granting alias zero in every Slice" taggedAs(SlowTest) in {
      run(dut => {
        // Two alias bits deliberately differ from PA[13:12]. A two-bit test
        // catches both alias truncation and selecting the new request's zero.
        for (slice <- 0 until 4) {
          val addr = BigInt(0x4000 + slice * 64)
          val initial = Seq(BigInt(0x10203040 + slice), (BigInt(1) << 248) + ownerAlias)
          // Independent Core store intent: neither beat comes from DUT output.
          val dirty = Seq(initial.head ^ BigInt("fedcba9876543210", 16),
            initial(1) ^ (BigInt(0xa5 + slice) << 120))
          val firstTxn = 16 + slice * 4
          dut.io.downTxRsp.ready.poke(false.B)
          request(dut, CompactChiOpcode.Req.ReadUnique, addr, firstTxn, alias = ownerAlias)
          homeRead(dut, DownstreamOpcode.ReadUnique, addr, initial, resp = 2, dbid = 80 + slice)
          waitFor(dut, "Home read CompAck")(dut.io.downTxRsp.valid.peek().litToBoolean)
          dut.io.downTxRsp.bits.opcode.expect(DownstreamResponseOpcode.CompAck)
          dut.io.downTxRsp.bits.txnID.expect((80 + slice).U)
          dut.io.downTxRsp.bits.tgtID.expect(home.U)
          dut.io.downTxRsp.ready.poke(true.B)
          dut.clock.step()
          val firstDbid = coreData(dut, firstTxn, initial, resp = 2)
          coreRsp(dut, CompactChiOpcode.Rsp.CompAck, firstDbid)
          waitFor(dut, "initial owner drains")(dut.io.resources.mshrs.peek().litValue == 0)

          request(dut, CompactChiOpcode.Req.ReadShared, addr, firstTxn + 1, alias = 0)
          waitFor(dut, "old alias Snoop")(dut.io.upSnp.valid.peek().litToBoolean)
          val snp = dut.io.upSnp.bits
          val snpTxn = snp.txnID.peek().litValue // Opaque DUT allocation, echoed only.
          for (_ <- 0 until 3) {
            dut.io.upSnp.valid.expect(true.B)
            snp.opcode.expect(CompactChiOpcode.Snp.SnpToInvalid)
            snp.srcID.expect(l2.U)
            snp.tgtID.expect(core.U)
            snp.addr.expect((addr >> 3).U)
            snp.tagAlias.expect(ownerAlias.U)
            snp.txnID.expect(snpTxn.U)
            dut.io.upDat.valid.expect(false.B)
            dut.io.downReq.valid.expect(false.B)
            dut.clock.step()
          }
          dut.io.upSnp.ready.poke(true.B)
          dut.clock.step()
          dut.io.upSnp.ready.poke(false.B)

          // The old owner wrote the line after its UC grant. Its invalidating
          // Snoop answer returns those exact bytes with I_PD, including a stall
          // between the beats; alias zero must not read the stale initial data.
          for (beat <- 0 until 2) {
            val b = dut.io.upDatIn.bits
            b.opcode.poke(CompactChiOpcode.Dat.SnpRespData)
            b.txnID.poke(snpTxn.U)
            b.srcID.poke(core.U)
            b.tgtID.poke(l2.U)
            b.resp.poke(4.U) // I_PD
            b.respErr.poke(0.U)
            b.traceTag.poke(false.B)
            b.byteEnable.poke(((BigInt(1) << 32) - 1).U)
            b.dataID.poke(beat.U)
            b.data.poke(dirty(beat).U)
            dut.io.upDatIn.valid.poke(true.B)
            waitFor(dut, s"old alias data beat $beat")(dut.io.upDatIn.ready.peek().litToBoolean)
            dut.clock.step()
            dut.io.upDatIn.valid.poke(false.B)
            if (beat == 0) {
              for (_ <- 0 until 3) {
                dut.io.upDat.valid.expect(false.B)
                dut.clock.step()
              }
            }
          }
          val nextDbid = coreData(dut, firstTxn + 1, dirty, resp = 1)
          coreRsp(dut, CompactChiOpcode.Rsp.CompAck, nextDbid)
          waitFor(dut, "new alias drains")(dut.io.resources.mshrs.peek().litValue == 0)

          // Behavioral metadata check: the new alias is now the same owner,
          // so its reread must be a data hit without another self-Snoop.
          request(dut, CompactChiOpcode.Req.ReadShared, addr, firstTxn + 2, alias = 0)
          val hitDbid = coreData(dut, firstTxn + 2, dirty, resp = 1, () => {
            dut.io.upSnp.valid.expect(false.B)
            dut.io.downReq.valid.expect(false.B)
          })
          coreRsp(dut, CompactChiOpcode.Rsp.CompAck, hitDbid)
          waitFor(dut, "alias-zero reread drains")(dut.io.resources.mshrs.peek().litValue == 0)
          dut.io.resources.responses.expect(0.U)
          dut.io.resources.writebacks.expect(0.U)
          dut.io.upSnp.valid.expect(false.B)
          dut.io.downReq.valid.expect(false.B)
        }
      }, aliasBits = 2)
    }
  }

  for (ownerAlias <- 1 to 3) {
    it should s"recall victim alias $ownerAlias when a full set is replaced by alias zero" taggedAs(SlowTest) in {
      run(dut => {
        // Both ways hold real Core clients. Any valid replacement choice must
        // recall one of these independent owner records, never the new address.
        for (slice <- 0 until 4) {
          val base = BigInt(0x10000 + ownerAlias * 0x2000 + slice * 64)
          val oldLines = Seq(base, base + 0x200) // Same set/Slice, different tags.
          val newLine = base + 0x400
          val dirty = oldLines.zipWithIndex.map { case (addr, way) =>
            addr -> Seq((BigInt(1) << (200 + way)) + ownerAlias * 0x100 + slice,
              (BigInt(1) << (248 - way)) + 0xa500 + ownerAlias * 4 + way)
          }.toMap
          for ((addr, index) <- oldLines.zipWithIndex) {
            dut.io.downTxRsp.ready.poke(false.B)
            request(dut, CompactChiOpcode.Req.ReadUnique, addr, 40 + index, alias = ownerAlias)
            val initial = Seq(BigInt(0x100 + index), BigInt(0x200 + index))
            homeRead(dut, DownstreamOpcode.ReadUnique, addr, initial, resp = 2, dbid = 90 + index)
            waitFor(dut, "owner refill CompAck")(dut.io.downTxRsp.valid.peek().litToBoolean)
            dut.io.downTxRsp.bits.opcode.expect(DownstreamResponseOpcode.CompAck)
            dut.io.downTxRsp.bits.txnID.expect((90 + index).U)
            dut.io.downTxRsp.ready.poke(true.B)
            dut.clock.step()
            val dbid = coreData(dut, 40 + index, initial, resp = 2)
            coreRsp(dut, CompactChiOpcode.Rsp.CompAck, dbid)
            waitFor(dut, "old owner drains")(dut.io.resources.mshrs.peek().litValue == 0)
          }
          val fresh = Seq((BigInt(1) << 221) + 0x3333, (BigInt(1) << 250) + 0x4444)
          dut.io.downTxRsp.ready.poke(false.B)
          dut.io.downReq.ready.poke(false.B)
          request(dut, CompactChiOpcode.Req.ReadUnique, newLine, 42, alias = 0)
          // homeRead consumes exactly the incoming read; stop a later Victim REQ
          // until its identity can be checked independently below.
          waitFor(dut, "new-line read offer")(dut.io.downReq.valid.peek().litToBoolean)
          dut.io.downReq.ready.poke(true.B)
          homeRead(dut, DownstreamOpcode.ReadUnique, newLine, fresh, resp = 2, dbid = 92)
          dut.io.downReq.ready.poke(false.B)
          waitFor(dut, "replacement read CompAck")(dut.io.downTxRsp.valid.peek().litToBoolean)
          dut.io.downTxRsp.bits.opcode.expect(DownstreamResponseOpcode.CompAck)
          dut.io.downTxRsp.bits.txnID.expect(92.U)
          dut.io.downTxRsp.ready.poke(true.B)
          dut.clock.step()
          waitFor(dut, "Victim Snoop")(dut.io.upSnp.valid.peek().litToBoolean)
          val snp = dut.io.upSnp.bits
          val victim = snp.addr.peek().litValue << 3
          withClue("Victim address must name an existing owner, not the new request: ") {
            oldLines should contain(victim)
          }
          val snpTxn = snp.txnID.peek().litValue
          for (_ <- 0 until 3) {
            dut.io.upSnp.valid.expect(true.B)
            snp.opcode.expect(CompactChiOpcode.Snp.SnpToInvalid)
            snp.addr.expect((victim >> 3).U)
            snp.tagAlias.expect(ownerAlias.U)
            snp.tgtID.expect(core.U)
            snp.txnID.expect(snpTxn.U)
            dut.clock.step()
          }
          dut.io.upSnp.ready.poke(true.B)
          dut.clock.step()
          dut.io.upSnp.ready.poke(false.B)
          dut.io.downTxDat.ready.poke(false.B)
          for (beat <- 0 until 2) {
            val data = dut.io.upDatIn.bits
            data.opcode.poke(CompactChiOpcode.Dat.SnpRespData)
            data.srcID.poke(core.U)
            data.tgtID.poke(l2.U)
            data.txnID.poke(snpTxn.U)
            data.dataID.poke(beat.U)
            data.resp.poke(4.U) // I_PD: old Core store intent goes back to Home.
            data.respErr.poke(0.U)
            data.traceTag.poke(false.B)
            data.byteEnable.poke(((BigInt(1) << 32) - 1).U)
            data.data.poke(dirty(victim)(beat).U)
            dut.io.upDatIn.valid.poke(true.B)
            waitFor(dut, "Victim Snoop data ready")(dut.io.upDatIn.ready.peek().litToBoolean)
            dut.clock.step()
            dut.io.upDatIn.valid.poke(false.B)
          }
          waitFor(dut, "dirty Victim WriteBackFull")(dut.io.downReq.valid.peek().litToBoolean)
          val wb = dut.io.downReq.bits
          wb.opcode.expect(DownstreamOpcode.WriteBackFull)
          wb.addr.expect(victim.U)
          wb.expCompAck.expect(false.B)
          val wbTxn = wb.txnID.peek().litValue
          dut.io.downReq.ready.poke(true.B)
          dut.clock.step()
          val rsp = dut.io.downRsp.bits
          rsp.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
          rsp.txnID.poke(wbTxn.U)
          rsp.srcID.poke(home.U)
          rsp.tgtID.poke(l2.U)
          rsp.dbID.poke(93.U)
          rsp.resp.poke(0.U)
          rsp.respErr.poke(0.U)
          rsp.pCrdType.poke(0.U)
          rsp.traceTag.poke(false.B)
          dut.io.downRsp.valid.poke(true.B)
          waitFor(dut, "Victim DBID ready")(dut.io.downRsp.ready.peek().litToBoolean)
          dut.clock.step()
          dut.io.downRsp.valid.poke(false.B)
          for (beat <- 0 until 2) {
            waitFor(dut, "Victim CopyBack data")(dut.io.downTxDat.valid.peek().litToBoolean)
            val data = dut.io.downTxDat.bits
            data.opcode.expect(DownstreamDataOpcode.CopyBackWrData)
            data.txnID.expect(93.U)
            data.tgtID.expect(home.U)
            data.dataID.expect((beat * 2).U)
            data.data.expect(dirty(victim)(beat).U)
            data.resp.expect(6.U)
            dut.io.downTxDat.ready.poke(true.B)
            dut.clock.step()
            dut.io.downTxDat.ready.poke(false.B)
          }
          dut.io.downTxDat.ready.poke(true.B)
          val newDbid = coreData(dut, 42, fresh, resp = 2)
          coreRsp(dut, CompactChiOpcode.Rsp.CompAck, newDbid)
          waitFor(dut, "replacement drains")(dut.io.resources.mshrs.peek().litValue == 0)
          dut.io.resources.writebacks.expect(0.U)
          dut.io.resources.responses.expect(0.U)
        }
      }, aliasBits = 2)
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

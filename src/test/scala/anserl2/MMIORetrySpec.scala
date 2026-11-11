package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/** Real top-level route: raw PCrdGrant TxnID is deliberately not an owner ID. */
class MMIORetrySpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, wbbReserved = 2)
  private val mmioTxn = BigInt(2048)

  private def init(dut: L2CacheCreditHarness): Unit = {
    dut.io.l2NodeId.poke(1.U)
    dut.io.homeNodeId.poke(8.U)
    dut.io.flush.poke(false.B)
    dut.io.req.valid.poke(false.B)
    dut.io.evt.valid.poke(false.B)
    dut.io.prefetchTask.valid.poke(false.B)
    dut.io.upRspIn.valid.poke(false.B)
    dut.io.upDatIn.valid.poke(false.B)
    dut.io.upRsp.ready.poke(false.B)
    dut.io.upDat.ready.poke(false.B)
    dut.io.upSnp.ready.poke(true.B)
    dut.io.downReq.ready.poke(false.B)
    dut.io.downRsp.valid.poke(false.B)
    dut.io.downDat.valid.poke(false.B)
    dut.io.downSnp.valid.poke(false.B)
    dut.io.downTxRsp.ready.poke(true.B)
    dut.io.downTxDat.ready.poke(false.B)
    dut.io.directorySet.poke(0.U)
    dut.io.directoryWay.poke(0.U)
    dut.io.vaddr.poke(0.U)
    dut.clock.step(4)
  }
  private def waitFor(dut: L2CacheCreditHarness)(condition: => Boolean): Unit = {
    var cycles = 0
    while (!condition && cycles < 100) { dut.clock.step(); cycles += 1 }
    withClue(s"timeout after $cycles cycles: ") { condition shouldBe true }
  }
  private def response(dut: L2CacheCreditHarness, opcode: UInt, txn: BigInt,
    kind: Int = 3, src: Int = 8, dbid: Int = 12, trace: Boolean = false): Unit = {
    dut.io.downRsp.bits.opcode.poke(opcode)
    dut.io.downRsp.bits.txnID.poke(txn.U)
    dut.io.downRsp.bits.srcID.poke(src.U)
    dut.io.downRsp.bits.tgtID.poke(1.U)
    dut.io.downRsp.bits.pCrdType.poke(kind.U)
    dut.io.downRsp.bits.dbID.poke(dbid.U)
    dut.io.downRsp.bits.respErr.poke(0.U)
    dut.io.downRsp.bits.resp.poke(0.U)
    dut.io.downRsp.bits.traceTag.poke(trace.B)
    dut.io.downRsp.valid.poke(true.B)
    waitFor(dut)(dut.io.downRsp.ready.peek().litToBoolean)
    dut.clock.step()
    dut.io.downRsp.valid.poke(false.B)
  }
  private def request(dut: L2CacheCreditHarness, opcode: UInt, txn: Int, addr: Int, size: Int = 6): Unit = {
    dut.io.req.bits.opcode.poke(opcode)
    dut.io.req.bits.txnID.poke(txn.U)
    dut.io.req.bits.srcID.poke(3.U)
    dut.io.req.bits.tgtID.poke(1.U)
    dut.io.req.bits.addr.poke(addr.U)
    dut.io.req.bits.size.poke(size.U)
    dut.io.req.bits.traceTag.poke(false.B)
    val mmio = opcode.litValue == CompactChiOpcode.Req.ReadNoSnp.litValue ||
      opcode.litValue == CompactChiOpcode.Req.WriteNoSnpPtl.litValue ||
      opcode.litValue == CompactChiOpcode.Req.WriteNoSnpFull.litValue
    dut.io.req.bits.ns.poke(mmio.B)
    dut.io.req.bits.memAttr.poke(5.U)
    dut.io.req.bits.order.poke(0.U)
    dut.io.req.bits.excl.poke(false.B)
    dut.io.req.bits.wayValid.poke(false.B)
    dut.io.req.bits.expCompData.poke(true.B)
    dut.io.req.valid.poke(true.B)
    waitFor(dut)(dut.io.req.ready.peek().litToBoolean)
    dut.clock.step()
    dut.io.req.valid.poke(false.B)
  }
  // CHI REQ contains nested MemAttr/MPAM records. Snapshot every leaf so
  // retry comparisons cover optional fields as well as the scalar header.
  private def reqFields(data: Data, prefix: String = ""): Map[String, UInt] = data match {
    case record: Record => record.elements.toSeq.flatMap { case (name, field) =>
      reqFields(field, if (prefix.isEmpty) name else s"$prefix.$name")
    }.toMap
    case field: UInt => Map(prefix -> field)
    case field => throw new IllegalArgumentException(s"unsupported REQ field $prefix: $field")
  }
  private def takeReq(dut: L2CacheCreditHarness): Map[String, BigInt] = {
    waitFor(dut)(dut.io.downReq.valid.peek().litToBoolean)
    val values = reqFields(dut.io.downReq.bits).map { case (name, field) => name -> field.peek().litValue }
    dut.io.downReq.ready.poke(true.B)
    dut.clock.step()
    dut.io.downReq.ready.poke(false.B)
    values
  }
  private def readData(dut: L2CacheCreditHarness, txn: BigInt, beat: Int, value: Int,
    separated: Boolean = false, src: Int = 8): Unit = {
    dut.io.downDat.bits.opcode.poke(if (separated) DownstreamDataOpcode.DataSepResp
      else DownstreamDataOpcode.CompData)
    dut.io.downDat.bits.txnID.poke(txn.U)
    dut.io.downDat.bits.srcID.poke(src.U)
    dut.io.downDat.bits.tgtID.poke(1.U)
    dut.io.downDat.bits.homeNID.poke(8.U)
    dut.io.downDat.bits.dbID.poke(21.U)
    dut.io.downDat.bits.dataID.poke((beat * 2).U)
    dut.io.downDat.bits.data.poke(value.U)
    dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(value).U)
    dut.io.downDat.bits.poison.poke(0.U)
    dut.io.downDat.bits.respErr.poke(0.U)
    dut.io.downDat.bits.resp.poke(0.U)
    dut.io.downDat.bits.traceTag.poke(true.B)
    dut.io.downDat.valid.poke(true.B)
    waitFor(dut)(dut.io.downDat.ready.peek().litToBoolean)
    dut.clock.step()
    dut.io.downDat.valid.poke(false.B)
  }
  private def assertReissue(dut: L2CacheCreditHarness, first: Map[String, BigInt]): Unit = {
    waitFor(dut)(dut.io.downReq.valid.peek().litToBoolean)
    dut.io.downReq.valid.expect(true.B)
    val fields = reqFields(dut.io.downReq.bits)
    fields.keySet shouldBe first.keySet
    for (_ <- 0 until 5) {
      first.foreach { case (name, value) =>
        val expected = name match {
          case "allowRetry" => BigInt(0)
          case "pCrdType" => BigInt(3)
          case _ => value
        }
        fields(name).expect(expected.U)
      }
      dut.clock.step()
    }
    dut.io.downReq.ready.poke(true.B)
    dut.clock.step()
    dut.io.downReq.ready.poke(false.B)
  }

  it should "complete two MMIO entries after out-of-order Retry credits" taggedAs(SlowTest) in {
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
      prefetchConfig = prefetch.PrefetchConfig(pbop = None)))
      .withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut)
      request(dut, CompactChiOpcode.Req.ReadNoSnp, 7, 0x1020, 2)
      val entry0Req = takeReq(dut)
      dut.io.homeNodeId.poke(9.U)
      request(dut, CompactChiOpcode.Req.ReadNoSnp, 8, 0x2020, 2)
      val entry1Req = takeReq(dut)
      entry0Req("txnID") shouldBe mmioTxn
      entry1Req("txnID") shouldBe mmioTxn + 1

      // Cache a credit for entry 1 before either RetryAck is observed.
      response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff, kind = 4, src = 9)
      waitFor(dut)(dut.io.resources.credits.peek().litValue == 1)
      response(dut, DownstreamResponseOpcode.RetryAck, mmioTxn, kind = 3, src = 8)
      waitFor(dut)(dut.io.resources.retryOwners.peek().litValue == 1)
      response(dut, DownstreamResponseOpcode.RetryAck, mmioTxn + 1, kind = 4, src = 9)
      // Physical arrival and dispatch are asynchronous to sender acceptance.
      // Entry 1 consumes its early credit and reissues; entry 0 still owns the
      // only unmatched RetryAck until its later type-3 credit arrives.
      waitFor(dut)(dut.io.downReq.valid.peek().litToBoolean)
      dut.io.downReq.bits.txnID.expect((mmioTxn + 1).U)
      dut.io.downReq.bits.pCrdType.expect(4.U)
      dut.io.downReq.bits.allowRetry.expect(false.B)
      dut.io.resources.retryOwners.expect(1.U)
      // The later credit uses the raw, non-owner TxnID.
      response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff, kind = 3, src = 8)

      val reissued = scala.collection.mutable.Map.empty[BigInt, BigInt]
      dut.io.downReq.ready.poke(false.B)
      var cycles = 0
      while (reissued.size < 2 && cycles < 30) {
        if (dut.io.downReq.valid.peek().litToBoolean) {
          val txn = dut.io.downReq.bits.txnID.peek().litValue
          reissued(txn) = dut.io.downReq.bits.pCrdType.peek().litValue
          dut.io.downReq.bits.allowRetry.expect(false.B)
          dut.io.downReq.ready.poke(true.B)
          dut.clock.step()
          dut.io.downReq.ready.poke(false.B)
        } else {
          dut.clock.step()
        }
        cycles += 1
      }
      reissued shouldBe Map(mmioTxn -> BigInt(3), mmioTxn + 1 -> BigInt(4))

      response(dut, DownstreamResponseOpcode.RespSepData, mmioTxn, src = 8)
      response(dut, DownstreamResponseOpcode.RespSepData, mmioTxn + 1, src = 9)
      readData(dut, mmioTxn, 1, 0x1111, separated = true, src = 8)
      readData(dut, mmioTxn + 1, 1, 0x2222, separated = true, src = 9)
      dut.io.upDat.ready.poke(true.B)
      val upstream = scala.collection.mutable.Set.empty[BigInt]
      cycles = 0
      while (upstream.size < 2 && cycles < 30) {
        if (dut.io.upDat.valid.peek().litToBoolean) upstream += dut.io.upDat.bits.txnID.peek().litValue
        dut.clock.step()
        cycles += 1
      }
      upstream shouldBe Set(BigInt(7), BigInt(8))
      waitFor(dut)(dut.io.resources.retryOwners.peek().litValue == 0 &&
        dut.io.resources.credits.peek().litValue == 0 &&
        dut.io.resources.controllers.peek().litValue == 0)
    }
  }

  it should "let a retrying read coexist with another MMIO write completion" taggedAs(SlowTest) in {
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
      prefetchConfig = prefetch.PrefetchConfig(pbop = None)))
      .withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut)
      request(dut, CompactChiOpcode.Req.ReadNoSnp, 7, 0x1020, 2)
      val readReq = takeReq(dut)
      request(dut, CompactChiOpcode.Req.WriteNoSnpFull, 8, 0x2000)
      waitFor(dut)(dut.io.upRsp.valid.peek().litToBoolean)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.DBIDResp)
      val upDbid = dut.io.upRsp.bits.dbID.peek().litValue
      dut.io.upRsp.ready.poke(true.B)
      dut.clock.step()
      dut.io.upRsp.ready.poke(false.B)
      for (beat <- 0 until 2) {
        dut.io.upDatIn.bits.opcode.poke(CompactChiOpcode.Dat.NonCopyBackWrData)
        dut.io.upDatIn.bits.txnID.poke(upDbid.U)
        dut.io.upDatIn.bits.srcID.poke(3.U)
        dut.io.upDatIn.bits.tgtID.poke(1.U)
        dut.io.upDatIn.bits.traceTag.poke(false.B)
        dut.io.upDatIn.bits.dataID.poke(beat.U)
        dut.io.upDatIn.bits.data.poke((0x3000 + beat).U)
        dut.io.upDatIn.bits.byteEnable.poke("hffffffff".U)
        dut.io.upDatIn.valid.poke(true.B)
        waitFor(dut)(dut.io.upDatIn.ready.peek().litToBoolean)
        dut.clock.step()
        dut.io.upDatIn.valid.poke(false.B)
      }
      val writeReq = takeReq(dut)
      readReq("txnID") shouldBe mmioTxn
      writeReq("txnID") shouldBe mmioTxn + 1

      response(dut, DownstreamResponseOpcode.RetryAck, mmioTxn, kind = 3, src = 8)
      response(dut, DownstreamResponseOpcode.DBIDResp, mmioTxn + 1, src = 8, dbid = 12)
      dut.io.downTxDat.ready.poke(false.B)
      waitFor(dut)(dut.io.downTxDat.valid.peek().litToBoolean)
      dut.io.downTxDat.bits.txnID.expect(12.U)
      response(dut, DownstreamResponseOpcode.Comp, mmioTxn + 1, src = 8)
      for (beat <- 0 until 2) {
        waitFor(dut)(dut.io.downTxDat.valid.peek().litToBoolean)
        dut.io.downTxDat.bits.dataID.expect((beat * 2).U)
        dut.io.downTxDat.bits.data.expect((0x3000 + beat).U)
        dut.io.downTxDat.ready.poke(true.B)
        dut.clock.step()
        dut.io.downTxDat.ready.poke(false.B)
      }
      waitFor(dut)(dut.io.upRsp.valid.peek().litToBoolean)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
      dut.io.upRsp.bits.txnID.expect(8.U)
      dut.io.upRsp.ready.poke(true.B)
      dut.clock.step()
      dut.io.upRsp.ready.poke(false.B)
      dut.io.resources.retryOwners.expect(1.U)

      response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff, kind = 3, src = 8)
      assertReissue(dut, readReq)
      response(dut, DownstreamResponseOpcode.RespSepData, mmioTxn, src = 8)
      readData(dut, mmioTxn, 1, 0x4444, separated = true, src = 8)
      dut.io.upDat.ready.poke(true.B)
      waitFor(dut)(dut.io.upDat.valid.peek().litToBoolean)
      dut.io.upDat.bits.txnID.expect(7.U)
      dut.clock.step()
      waitFor(dut)(dut.io.resources.retryOwners.peek().litValue == 0 &&
        dut.io.resources.controllers.peek().litValue == 0)
    }
  }

  for (order <- Seq("retry-first", "credit-first", "adjacent" , "mismatch")) {
    it should s"retry an MMIO read with $order credit arrival and preserve every REQ field" in {
      test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
        prefetchConfig = prefetch.PrefetchConfig(pbop = None)))
        .withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
        init(dut)
        request(dut, CompactChiOpcode.Req.ReadNoSnp, 7, 0x1020, 2)
        val first = takeReq(dut)
        first("txnID") shouldBe mmioTxn
        first("allowRetry") shouldBe 1
        first("pCrdType") shouldBe 0
        dut.io.req.bits.addr.poke(0x7770.U)
        dut.io.req.bits.memAttr.poke(0.U) // Inactive incoming request cannot alter the saved TXREQ.
        if (order == "credit-first" || order == "adjacent") {
          response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff)
          if (order == "credit-first") dut.clock.step(4)
        }
        response(dut, DownstreamResponseOpcode.RetryAck, mmioTxn)
        if (order == "retry-first" || order == "mismatch") {
          for (_ <- 0 until 5) { dut.io.downReq.valid.expect(false.B); dut.clock.step() }
          if (order == "mismatch") {
            response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff, kind = 4)
            response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff, src = 9)
            for (_ <- 0 until 5) { dut.io.downReq.valid.expect(false.B); dut.clock.step() }
          }
          response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff)
        }
        // A multi-entry bridge can accept another request while this entry waits for credit.
        dut.io.req.ready.expect(true.B)
        assertReissue(dut, first)
        if (order == "retry-first") {
          response(dut, DownstreamResponseOpcode.RespSepData, mmioTxn, trace = true)
        }
        readData(dut, mmioTxn, 1, 0x1234, separated = order == "retry-first")
        waitFor(dut)(dut.io.upDat.valid.peek().litToBoolean)
        dut.io.upDat.bits.txnID.expect(7.U)
        dut.io.upDat.bits.data.expect(0x1234.U)
        dut.io.upDat.bits.traceTag.expect(true.B)
        dut.clock.step(5)
        dut.io.upDat.ready.poke(true.B)
        dut.clock.step()
        waitFor(dut)(dut.io.req.ready.peek().litToBoolean)
        dut.io.resources.retryOwners.expect(0.U)
        dut.io.resources.credits.expect((if (order == "mismatch") 2 else 0).U)
      }
    }
  }

  it should "grant one matching credit to only one of a Cacheable and MMIO request" in {
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
      prefetchConfig = prefetch.PrefetchConfig(pbop = None)))
      .withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut)
      request(dut, CompactChiOpcode.Req.ReadOnce, 11, 0x1000)
      val cacheReq = takeReq(dut)
      val cacheTxn = cacheReq("txnID")
      cacheTxn should be < mmioTxn
      request(dut, CompactChiOpcode.Req.ReadNoSnp, 12, 0x3020, 2)
      val mmioReq = takeReq(dut)
      response(dut, DownstreamResponseOpcode.RetryAck, cacheTxn)
      response(dut, DownstreamResponseOpcode.RetryAck, mmioTxn)
      waitFor(dut)(dut.io.resources.retryOwners.peek().litValue == 2)
      response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff)
      // Cacheable owners have priority, but this credit must not also arm MMIO.
      dut.io.downReq.ready.poke(true.B)
      waitFor(dut)(dut.io.downReq.valid.peek().litToBoolean)
      dut.io.downReq.bits.txnID.expect(cacheTxn.U)
      dut.io.downReq.bits.allowRetry.expect(false.B)
      dut.clock.step()
      dut.io.downReq.ready.poke(false.B)
      for (_ <- 0 until 6) { dut.io.downReq.valid.expect(false.B); dut.clock.step() }
      dut.io.resources.retryOwners.expect(1.U)
      response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff)
      assertReissue(dut, mmioReq)
      for (beat <- 0 until 2) readData(dut, cacheTxn, beat, 0x1010 + beat)
      readData(dut, mmioTxn, 1, 0x3030)
      dut.io.upDat.ready.poke(true.B)
      var cacheBeats = Set.empty[Int]
      var mmioBeats = Set.empty[Int]
      var elapsed = 0
      while ((cacheBeats.size != 2 || mmioBeats.size != 1) && elapsed < 100) {
        if (dut.io.upDat.valid.peek().litToBoolean) {
          val txn = dut.io.upDat.bits.txnID.peek().litValue
          val beat = dut.io.upDat.bits.dataID.peek().litValue.toInt
          if (txn == 11) {
            cacheBeats should not contain beat
            dut.io.upDat.bits.data.expect((0x1010 + beat).U)
            cacheBeats += beat
          } else {
            txn shouldBe 12
            mmioBeats should not contain beat
            dut.io.upDat.bits.data.expect(0x3030.U)
            mmioBeats += beat
          }
        }
        dut.clock.step()
        elapsed += 1
      }
      cacheBeats shouldBe Set(0, 1)
      mmioBeats shouldBe Set(1)
      waitFor(dut)(dut.io.resources.controllers.peek().litValue == 0 &&
        dut.io.resources.mshrs.peek().litValue == 0)
      dut.io.resources.retryOwners.expect(0.U)
      dut.io.resources.credits.expect(0.U)
    }
  }

  for (combined <- Seq(false, true)) {
  it should s"retain full MMIO write data through Retry with combined completion=$combined" in {
    test(new L2CacheCreditHarness(CompactChiParams(tagAliasBits = 1), ChiParams(), p,
      prefetchConfig = prefetch.PrefetchConfig(pbop = None)))
      .withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut)
      request(dut, CompactChiOpcode.Req.WriteNoSnpFull, 9, 0x2000)
      waitFor(dut)(dut.io.upRsp.valid.peek().litToBoolean)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.DBIDResp)
      val upDbid = dut.io.upRsp.bits.dbID.peek().litValue
      dut.io.upRsp.ready.poke(true.B)
      dut.clock.step()
      dut.io.upRsp.ready.poke(false.B)
      for (beat <- 0 until 2) {
        dut.io.upDatIn.bits.opcode.poke(CompactChiOpcode.Dat.NonCopyBackWrData)
        dut.io.upDatIn.bits.txnID.poke(upDbid.U)
        dut.io.upDatIn.bits.srcID.poke(3.U)
        dut.io.upDatIn.bits.tgtID.poke(1.U)
        dut.io.upDatIn.bits.traceTag.poke(false.B)
        dut.io.upDatIn.bits.dataID.poke(beat.U)
        dut.io.upDatIn.bits.data.poke((0x1111 + beat).U)
        dut.io.upDatIn.bits.byteEnable.poke("hffffffff".U)
        dut.io.upDatIn.valid.poke(true.B)
        waitFor(dut)(dut.io.upDatIn.ready.peek().litToBoolean)
        dut.clock.step()
        dut.io.upDatIn.valid.poke(false.B)
      }
      val first = takeReq(dut)
      response(dut, DownstreamResponseOpcode.RetryAck, mmioTxn)
      dut.io.downTxDat.valid.expect(false.B)
      response(dut, DownstreamResponseOpcode.PCrdGrant, 0xfff)
      assertReissue(dut, first)
      if (combined) response(dut, DownstreamResponseOpcode.CompDBIDResp, mmioTxn, trace = true)
      else {
        response(dut, DownstreamResponseOpcode.Comp, mmioTxn, trace = true)
        response(dut, DownstreamResponseOpcode.DBIDResp, mmioTxn, trace = false)
      }
      for (beat <- 0 until 2) {
        waitFor(dut)(dut.io.downTxDat.valid.peek().litToBoolean)
        dut.io.downTxDat.bits.txnID.expect(12.U)
        dut.io.downTxDat.bits.dataID.expect((beat * 2).U)
        dut.io.downTxDat.bits.data.expect((0x1111 + beat).U)
        dut.io.downTxDat.bits.byteEnable.expect("hffffffff".U)
        dut.io.downTxDat.bits.ccID.expect(0.U)
        dut.io.downTxDat.bits.traceTag.expect(combined.B)
        // Completion waits for both physical data packets. The Home can
        // retain an already-transferred packet while its typed view is stalled.
        for (_ <- 0 until 5) {
          if (dut.physicalWritePackets.peek().litValue < 2) dut.io.upRsp.valid.expect(false.B)
          dut.clock.step()
        }
        dut.io.downTxDat.ready.poke(true.B)
        dut.clock.step()
        dut.io.downTxDat.ready.poke(false.B)
      }
      waitFor(dut)(dut.io.upRsp.valid.peek().litToBoolean)
      dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
      dut.io.upRsp.bits.txnID.expect(9.U)
      dut.io.upRsp.bits.traceTag.expect(true.B)
      dut.physicalWritePackets.expect(2.U)
      dut.io.upRsp.ready.poke(true.B)
      dut.clock.step()
      dut.io.resources.retryOwners.expect(0.U)
      dut.io.resources.credits.expect(0.U)
    }
  }
  }
}

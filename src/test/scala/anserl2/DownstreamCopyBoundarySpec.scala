package anserl2

import anserl2.compactchi._

import anserl2.chi.{CHIDAT, CHIREQ, CHIRSP, TXRSP}
import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/** Boundary probes use the real top, including its physical LinkMonitor. */
class DownstreamCopyTopHarness extends Module {
  private val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 4,
    wbbReserved = 2, mmioBridgeSize = 2)
  private val c = CompactChiParams(tagAliasBits = 1)
  private val d = ChiParams()
  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new CompactChiReqFlit(c, p.wayBits)))
    val upDat = Decoupled(new CompactChiDownDatFlit(c))
    val legacyReady = Input(Bool())
    val legacyReq = Output(Valid(new CHIREQ(d)))
    val txCredit = Input(Bool())
    val syscoack = Input(Bool())
    val syscoreq = Output(Bool())
    val flush = Input(Bool())
    val flushDone = Output(Bool())
    val homeDat = Flipped(Valid(new CHIDAT(d)))
    val rxDatCredit = Output(Bool())
    val txReq = Output(Valid(new CHIREQ(d)))
  })
  val cache = Module(new L2Cache(c, d, p))
  cache.io.req <> io.req
  io.upDat <> cache.io.upDat
  cache.io.vaddr := 0.U
  cache.io.l2NodeId := 1.U
  cache.io.homeNodeId := 8.U
  cache.io.flush := io.flush
  io.flushDone := cache.io.flushDone
  cache.io.directorySet := 0.U
  cache.io.directoryWay := 0.U
  cache.io.evt.valid := false.B
  cache.io.evt.bits := 0.U.asTypeOf(cache.io.evt.bits)
  cache.io.prefetchTask.valid := false.B
  cache.io.prefetchTask.bits := 0.U.asTypeOf(new PrefetchReq(p))
  cache.io.l1Prefetch.valid := false.B
  cache.io.l1Prefetch.bits := 0.U.asTypeOf(cache.io.l1Prefetch.bits)
  cache.io.upRsp.ready := true.B
  cache.io.upSnp.ready := true.B
  cache.io.upRspIn.valid := false.B
  cache.io.upRspIn.bits := 0.U.asTypeOf(cache.io.upRspIn.bits)
  cache.io.upDatIn.valid := false.B
  cache.io.upDatIn.bits := 0.U.asTypeOf(cache.io.upDatIn.bits)
  cache.io.downReq.ready := io.legacyReady
  cache.io.downTxRsp.ready := io.legacyReady
  cache.io.downTxDat.ready := io.legacyReady
  io.legacyReq.valid := cache.io.downReq.valid
  io.legacyReq.bits := cache.io.downReq.bits
  cache.io.downRsp.valid := false.B
  cache.io.downRsp.bits := 0.U.asTypeOf(new CHIRSP(d))
  cache.io.downDat.valid := false.B
  cache.io.downDat.bits := 0.U.asTypeOf(new CHIDAT(d))
  cache.io.downSnp.valid := false.B
  cache.io.downSnp.bits := 0.U.asTypeOf(cache.io.downSnp.bits)
  cache.io.chi.tx.linkactiveack := RegNext(cache.io.chi.tx.linkactivereq, false.B)
  cache.io.chi.rx.linkactivereq := true.B
  cache.io.chi.rxsactive := true.B
  cache.io.chi.syscoack := io.syscoack
  io.syscoreq := cache.io.chi.syscoreq
  cache.io.chi.tx.req.lcrdv := io.txCredit
  cache.io.chi.tx.rsp.lcrdv := false.B
  cache.io.chi.tx.dat.lcrdv := false.B
  cache.io.chi.rx.rsp.flitpend := false.B
  cache.io.chi.rx.rsp.flitv := false.B
  cache.io.chi.rx.rsp.flit := 0.U
  cache.io.chi.rx.snp.flitpend := false.B
  cache.io.chi.rx.snp.flitv := false.B
  cache.io.chi.rx.snp.flit := 0.U
  cache.io.chi.rx.dat.flitpend := true.B
  cache.io.chi.rx.dat.flitv := io.homeDat.valid
  cache.io.chi.rx.dat.flit := ChiTestWire.pack(io.homeDat.bits)
  io.rxDatCredit := cache.io.chi.rx.dat.lcrdv
  io.txReq.valid := cache.io.chi.tx.req.flitv
  io.txReq.bits := ChiTestWire.unpack(cache.io.chi.tx.req.flit, new CHIREQ(d))
}

class DownstreamCopyBoundarySpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def init(dut: DownstreamCopyTopHarness, coherent: Boolean = true): Unit = {
    dut.io.req.valid.poke(false.B)
    dut.io.upDat.ready.poke(false.B)
    dut.io.legacyReady.poke(false.B)
    dut.io.syscoack.poke(false.B)
    dut.io.flush.poke(false.B)
    dut.io.homeDat.valid.poke(false.B)
    dut.io.txCredit.poke(false.B)
    dut.clock.step(4)
    dut.io.syscoack.poke(coherent.B)
    dut.clock.step(4)
  }
  private def request(dut: DownstreamCopyTopHarness, opcode: UInt, txn: Int = 47): Unit = {
    dut.io.req.bits.opcode.poke(opcode)
    dut.io.req.bits.addr.poke(0x4000.U)
    dut.io.req.bits.size.poke(6.U)
    dut.io.req.bits.srcID.poke(2.U)
    dut.io.req.bits.tgtID.poke(1.U)
    dut.io.req.bits.txnID.poke(txn.U)
    dut.io.req.bits.order.poke(0.U)
    dut.io.req.bits.expCompData.poke(false.B)
    dut.io.req.bits.excl.poke(false.B)
    dut.io.req.bits.wayValid.poke(false.B)
    dut.io.req.bits.traceTag.poke(false.B)
    dut.io.req.valid.poke(true.B)
    var n = 0
    while (!dut.io.req.ready.peek().litToBoolean && n < 30) { dut.clock.step(); n += 1 }
    dut.io.req.ready.expect(true.B)
    dut.clock.step()
    dut.io.req.valid.poke(false.B)
  }
  private def waitReq(dut: DownstreamCopyTopHarness): Unit = {
    var n = 0
    while (!dut.io.legacyReq.valid.peek().litToBoolean && n < 60) { dut.clock.step(); n += 1 }
    dut.io.legacyReq.valid.expect(true.B)
  }

  for ((name, up, expected) <- Seq(
    ("CleanShared", CompactChiOpcode.Req.CleanShared, 0x08),
    ("CleanInvalid", CompactChiOpcode.Req.CleanInvalid, 0x09),
    ("MakeInvalid", CompactChiOpcode.Req.MakeInvalid, 0x0a))) {
    it should s"emit the E.b $name opcode on the active cacheable request path" in {
      // SPEC: IHI0050E.b §13.10.17, Table 13-12. Expected values come from E.b.
      test(new DownstreamCopyTopHarness).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
        init(dut)
        request(dut, up)
        waitReq(dut)
        dut.io.legacyReq.bits.opcode.expect(expected.U)
      }
    }
  }

  it should "retain a request when legacy ready is high but there is no physical credit" in {
    // SPEC: IHI0050E.b §14.2.1: a physical transfer requires an L-Credit.
    test(new DownstreamCopyTopHarness).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut)
      request(dut, CompactChiOpcode.Req.ReadNoSnp)
      waitReq(dut)
      dut.io.legacyReady.poke(true.B)
      for (_ <- 0 until 4) {
        dut.io.legacyReq.valid.expect(true.B)
        dut.io.legacyReq.bits.addr.expect(0x4000.U)
        dut.io.txReq.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.txCredit.poke(true.B)
      dut.clock.step()
      dut.io.txCredit.poke(false.B)
      var sent = 0
      for (_ <- 0 until 6) {
        if (dut.io.txReq.valid.peek().litToBoolean) sent += 1
        dut.clock.step()
      }
      sent shouldBe 1
    }
  }

  it should "wait for SYSCOACK before issuing a cache-enabling request" in {
    // SPEC: IHI0050E.b §15.2.1: coherent cache-enabling requests wait for SYSCOACK.
    test(new DownstreamCopyTopHarness).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut, coherent = false)
      dut.io.txCredit.poke(true.B)
      dut.clock.step(4)
      dut.io.txCredit.poke(false.B)
      request(dut, CompactChiOpcode.Req.ReadShared)
      for (_ <- 0 until 30) {
        dut.io.txReq.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.syscoack.poke(true.B)
      var sent = 0
      for (_ <- 0 until 12) {
        if (dut.io.txReq.valid.peek().litToBoolean) sent += 1
        dut.clock.step()
      }
      sent shouldBe 1
    }
  }

  it should "keep SYSCOREQ high until every Slice reports flushDone" in {
    // SPEC: IHI0050E.b §15.2 and §15.2.1: drain before coherency disconnect.
    test(new DownstreamCopyTopHarness).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut)
      dut.io.syscoreq.expect(true.B)
      dut.io.flush.poke(true.B)
      var n = 0
      while (!dut.io.flushDone.peek().litToBoolean && n < 100) {
        dut.io.syscoreq.expect(true.B)
        dut.clock.step()
        n += 1
      }
      dut.io.flushDone.expect(true.B)
      dut.clock.step(2)
      dut.io.syscoreq.expect(false.B)
    }
  }

  it should "complete coherency connection before honoring an early flush exit" in {
    // SPEC: IHI0050E.b §15.2: SYSCOREQ changes only when SYSCOACK matches.
    // flushDone alone cannot cancel a still-pending coherency connection.
    test(new DownstreamCopyTopHarness).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut, coherent = false)
      dut.io.flush.poke(true.B)
      var cycles = 0
      while (!dut.io.flushDone.peek().litToBoolean && cycles < 100) {
        dut.io.syscoreq.expect(true.B)
        dut.clock.step()
        cycles += 1
      }
      dut.io.flushDone.expect(true.B)
      dut.clock.step(3)
      dut.io.syscoreq.expect(true.B)
      dut.io.syscoack.poke(true.B)
      dut.clock.step(2)
      dut.io.syscoreq.expect(false.B)
      dut.io.syscoack.poke(false.B)
      dut.clock.step(3)
      dut.io.syscoreq.expect(false.B)
      dut.io.flush.poke(false.B)
      dut.clock.step(2)
      dut.io.syscoreq.expect(true.B)
    }
  }

  it should "retain two physical MMIO data flits arriving back to back while upstream stalls" in {
    // SPEC: IHI0050E.b §14.2.1: issued credits guarantee acceptance even if
    // the internal consumer later stalls. 64B MMIO is the AnserL2 extension.
    test(new DownstreamCopyTopHarness).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      init(dut)
      dut.io.txCredit.poke(true.B)
      dut.clock.step(4)
      dut.io.txCredit.poke(false.B)
      request(dut, CompactChiOpcode.Req.ReadNoSnp)
      var txn = BigInt(-1)
      var rxCredits = 0
      for (_ <- 0 until 20) {
        if (dut.io.txReq.valid.peek().litToBoolean) txn = dut.io.txReq.bits.txnID.peek().litValue
        if (dut.io.rxDatCredit.peek().litToBoolean) rxCredits += 1
        dut.clock.step()
      }
      txn should be >= BigInt(0)
      rxCredits should be >= 2
      // Both credits were advertised before the first data beat was sent.
      dut.io.homeDat.bits.opcode.poke(0x04.U) // CompData, Table 13-16.
      dut.io.homeDat.bits.txnID.poke(txn.U)
      dut.io.homeDat.bits.srcID.poke(8.U)
      dut.io.homeDat.bits.tgtID.poke(1.U)
      dut.io.homeDat.bits.respErr.poke(0.U)
      dut.io.homeDat.bits.resp.poke(0.U)
      dut.io.homeDat.bits.traceTag.poke(false.B)
      dut.io.homeDat.bits.poison.poke(0.U)
      dut.io.homeDat.valid.poke(true.B)
      for ((id, value) <- Seq((0, 0x1111), (2, 0x2222))) {
        dut.io.homeDat.bits.dataID.poke(id.U)
        dut.io.homeDat.bits.data.poke(value.U)
        dut.io.homeDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(value).U)
        dut.clock.step()
      }
      dut.io.homeDat.valid.poke(false.B)
      dut.clock.step(4)
      dut.io.upDat.ready.poke(true.B)
      var received = Seq.empty[(BigInt, BigInt)]
      for (_ <- 0 until 20) {
        if (dut.io.upDat.valid.peek().litToBoolean) {
          received :+= ((dut.io.upDat.bits.dataID.peek().litValue, dut.io.upDat.bits.data.peek().litValue))
        }
        dut.clock.step()
      }
      received shouldBe Seq((BigInt(0), BigInt(0x1111)), (BigInt(1), BigInt(0x2222)))
    }
  }
}

class DownstreamCopyTXRSPSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4)
  private def init(dut: TXRSP): Unit = {
    dut.io.l2NodeId.poke(1.U)
    dut.io.pipeRsp.valid.poke(false.B)
    dut.io.mshrRsp.valid.poke(false.B)
    dut.io.out.ready.poke(false.B)
    for (s <- dut.io.pipeStatusVec) s.valid.poke(false.B)
    dut.io.pipeRsp.bits.txTarget.poke((1 << TxTarget.ChiRsp).U)
    dut.io.pipeRsp.bits.srcID.poke(8.U)
    dut.io.pipeRsp.bits.chiOpcode.poke(1.U)
    dut.io.mshrRsp.bits.srcID.poke(1.U)
    dut.io.mshrRsp.bits.tgtID.poke(8.U)
    dut.io.mshrRsp.bits.opcode.poke(2.U)
  }
  it should "enqueue only the handshaken source when pipe and MSHR responses coincide" in {
    // Reference@101b795 TXRSP: one FIFO, pipe priority, at most one enqueue.
    test(new TXRSP(ChiParams(), p)) { dut =>
      init(dut)
      dut.io.pipeRsp.bits.txnID.poke(11.U)
      dut.io.mshrRsp.bits.txnID.poke(22.U)
      dut.io.pipeRsp.valid.poke(true.B)
      dut.io.mshrRsp.valid.poke(true.B)
      dut.io.mshrRsp.ready.expect(false.B)
      dut.clock.step()
      dut.io.pipeRsp.valid.poke(false.B)
      dut.io.mshrRsp.valid.poke(false.B)
      dut.io.out.ready.poke(true.B)
      var seen = Seq.empty[BigInt]
      for (_ <- 0 until 8) {
        if (dut.io.out.valid.peek().litToBoolean) seen :+= dut.io.out.bits.txnID.peek().litValue
        dut.clock.step()
      }
      seen shouldBe Seq(BigInt(11))
    }
  }
  it should "keep the queued response valid and unchanged when a new pipe response arrives" in {
    // Reference FIFO output is independent of input source valid and output ready.
    test(new TXRSP(ChiParams(), p)) { dut =>
      init(dut)
      dut.io.mshrRsp.bits.txnID.poke(22.U)
      dut.io.mshrRsp.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrRsp.valid.poke(false.B)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.txnID.expect(22.U)
      dut.io.pipeRsp.bits.txnID.poke(11.U)
      dut.io.pipeRsp.valid.poke(true.B)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.txnID.expect(22.U)
      dut.clock.step()
      dut.io.pipeRsp.valid.poke(false.B)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.txnID.expect(22.U)
    }
  }
}

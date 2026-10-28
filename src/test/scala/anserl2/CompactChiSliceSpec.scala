package anserl2

import anserl2.compactchi._
import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CompactChiSliceHarness(c: CompactChiParams = CompactChiParams(tagAliasBits = 1)) extends Module {
  private val d = ChiParams()
  private val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, wbbReserved = 2)
  val io = IO(new Bundle {
    val requester = Flipped(new CompactChiRequesterIO(c, p.wayBits))
    val downReq = Decoupled(new CHITXREQFlit(d))
    val downDat = Flipped(Decoupled(new CHIDownstreamData(d)))
    val downTxRsp = Decoupled(new CHIRSPFlit(d))
    val drained = Output(Bool())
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
  io.downTxRsp <> slice.io.downTxRsp
  slice.io.downTxDat.ready := true.B
  slice.io.downRsp.valid := false.B
  slice.io.downRsp.bits := 0.U.asTypeOf(new CHIDownstreamResp(d))
  slice.io.downSnp.valid := false.B
  slice.io.downSnp.bits := 0.U.asTypeOf(new CHISNPFlit(d))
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
  // ResourceStatus.ready is not a transaction obligation; report drain explicitly.
  io.drained := slice.io.msInfo.map(m => !m.valid).reduce(_ && _) &&
    slice.io.resources.responses === 0.U && slice.io.resources.queues === 0.U &&
    slice.io.resources.pipeline === 0.U && slice.io.resources.serializers === 0.U
}

class CompactChiSliceSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  for (c <- Seq(CompactChiParams(tagAliasBits = 1), CompactChiParams(txnIdBits = 10, dbidBits = 7, tagAliasBits = 1))) {
  it should s"complete ReadShared and Evict through the port with TxnID=${c.txnIdBits} DBID=${c.dbidBits}" taggedAs(FocusedTest, SlowTest) in {
    test(new CompactChiSliceHarness(c)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      val requestTxn = if (c.txnIdBits == 8) 37 else 549
      val eventTxn = requestTxn + 1
      val up = dut.io.requester
      up.req.valid.poke(false.B)
      up.evt.valid.poke(false.B)
      up.txRsp.valid.poke(false.B)
      up.txDat.valid.poke(false.B)
      up.rxRsp.ready.poke(false.B)
      up.rxDat.ready.poke(false.B)
      up.rxSnp.ready.poke(true.B)
      dut.io.downReq.ready.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      def waitFor(condition: => Boolean): Unit = {
        var cycles = 0
        while (!condition && cycles < 120) { dut.clock.step(); cycles += 1 }
        withClue(s"timeout after $cycles cycles") { condition shouldBe true }
      }
      dut.clock.step(4)
      up.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      up.req.bits.addr.poke(0x1000.U)
      up.req.bits.size.poke(6.U)
      up.req.bits.srcID.poke(2.U)
      up.req.bits.tgtID.poke(1.U)
      up.req.bits.txnID.poke(requestTxn.U)
      up.req.bits.excl.poke(false.B)
      up.req.bits.expCompData.poke(true.B)
      up.req.bits.wayValid.poke(false.B)
      up.req.bits.traceTag.poke(true.B)
      up.req.valid.poke(true.B)
      waitFor(up.req.ready.peek().litToBoolean)
      dut.clock.step()
      up.req.valid.poke(false.B)
      waitFor(dut.io.downReq.valid.peek().litToBoolean)
      dut.io.downReq.bits.opcode.expect(DownstreamOpcode.ReadNotSharedDirty)
      dut.io.downReq.bits.addr.expect(0x1000.U)
      dut.io.downReq.bits.expCompAck.expect(true.B)
      val owner = dut.io.downReq.bits.txnID.peek().litValue
      dut.clock.step(4)
      dut.io.downReq.bits.txnID.expect(owner.U)
      dut.io.downReq.ready.poke(true.B)
      dut.clock.step()
      // The downstream data may arrive in either order.
      for ((dataId, bytes) <- Seq((2, 0x2222), (0, 0x1111))) {
        dut.io.downDat.bits.txnID.poke(owner.U)
        dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.downDat.bits.srcID.poke(8.U)
        dut.io.downDat.bits.tgtID.poke(1.U)
        dut.io.downDat.bits.homeNID.poke(8.U)
        dut.io.downDat.bits.dbID.poke(41.U)
        dut.io.downDat.bits.resp.poke(1.U)
        dut.io.downDat.bits.respErr.poke(0.U)
        dut.io.downDat.bits.traceTag.poke(true.B)
        dut.io.downDat.bits.dataID.poke(dataId.U)
        dut.io.downDat.bits.data.poke(bytes.U)
        dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(bytes).U)
        dut.io.downDat.bits.poison.poke(0.U)
        dut.io.downDat.valid.poke(true.B)
        waitFor(dut.io.downDat.ready.peek().litToBoolean)
        dut.clock.step()
        dut.io.downDat.valid.poke(false.B)
      }
      var dbid = BigInt(0)
      for (beat <- 0 until 2) {
        waitFor(up.rxDat.valid.peek().litToBoolean)
        up.rxDat.bits.txnID.expect(requestTxn.U)
        up.rxDat.bits.tgtID.expect(2.U)
        up.rxDat.bits.srcID.expect(1.U)
        up.rxDat.bits.traceTag.expect(true.B)
        up.rxDat.bits.respErr.expect(0.U)
        up.rxDat.bits.dataID.expect(beat.U)
        up.rxDat.bits.data.expect((if (beat == 0) 0x1111 else 0x2222).U)
        val currentDbid = up.rxDat.bits.dbID.peek().litValue
        if (beat == 0) dbid = currentDbid else currentDbid shouldBe dbid
        dut.clock.step(6)
        up.rxDat.bits.data.expect((if (beat == 0) 0x1111 else 0x2222).U)
        up.rxDat.ready.poke(true.B)
        dut.clock.step()
        up.rxDat.ready.poke(false.B)
      }
      // CompAck is supplied only after the Core commits the completed data.
      up.txRsp.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
      up.txRsp.bits.txnID.poke(dbid.U)
      up.txRsp.bits.srcID.poke(2.U)
      up.txRsp.bits.tgtID.poke(1.U)
      up.txRsp.bits.respErr.poke(0.U)
      up.txRsp.bits.resp.poke(0.U)
      up.txRsp.bits.traceTag.poke(true.B)
      up.txRsp.valid.poke(true.B)
      waitFor(up.txRsp.ready.peek().litToBoolean)
      dut.clock.step()
      up.txRsp.valid.poke(false.B)
      waitFor(dut.io.drained.peek().litToBoolean)

      // Upgrade a still-valid Shared copy without returning its data again.
      up.req.bits.opcode.poke(CompactChiOpcode.Req.ReadUnique)
      up.req.bits.txnID.poke((requestTxn + 2).U)
      up.req.bits.expCompData.poke(false.B)
      up.req.valid.poke(true.B)
      waitFor(up.req.ready.peek().litToBoolean)
      dut.clock.step()
      up.req.valid.poke(false.B)
      waitFor(dut.io.downReq.valid.peek().litToBoolean)
      dut.io.downReq.bits.opcode.expect(DownstreamOpcode.ReadUnique)
      up.rxSnp.valid.expect(false.B)
      val upgradeOwner = dut.io.downReq.bits.txnID.peek().litValue
      dut.clock.step()
      for (beat <- 0 until 2) {
        dut.io.downDat.valid.poke(true.B)
        dut.io.downDat.bits.txnID.poke(upgradeOwner.U)
        dut.io.downDat.bits.dbID.poke(42.U)
        dut.io.downDat.bits.dataID.poke((beat * 2).U)
        dut.io.downDat.bits.resp.poke(2.U)
        up.rxSnp.valid.expect(false.B)
        up.rxDat.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.downDat.valid.poke(false.B)
      waitFor(up.rxRsp.valid.peek().litToBoolean)
      val upgradeDbid = up.rxRsp.bits.dbID.peek().litValue
      for (_ <- 0 until 4) {
        up.rxRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
        up.rxRsp.bits.txnID.expect((requestTxn + 2).U)
        up.rxRsp.bits.resp.expect(2.U)
        up.rxRsp.bits.dbID.expect(upgradeDbid.U)
        up.rxSnp.valid.expect(false.B)
        up.rxDat.valid.expect(false.B)
        dut.clock.step()
      }
      up.rxRsp.ready.poke(true.B)
      dut.clock.step()
      up.rxRsp.ready.poke(false.B)
      up.txRsp.bits.txnID.poke(upgradeDbid.U)
      up.txRsp.valid.poke(true.B)
      waitFor(up.txRsp.ready.peek().litToBoolean)
      dut.clock.step()
      up.txRsp.valid.poke(false.B)
      waitFor(dut.io.drained.peek().litToBoolean)

      up.evt.bits.opcode.poke(CompactChiOpcode.Evt.Evict)
      up.evt.bits.txnID.poke(eventTxn.U)
      up.evt.bits.srcID.poke(2.U)
      up.evt.bits.tgtID.poke(1.U)
      up.evt.bits.addr.poke(0x1000.U)
      up.evt.bits.wayValid.poke(false.B)
      up.evt.bits.traceTag.poke(true.B)
      up.evt.valid.poke(true.B)
      waitFor(up.evt.ready.peek().litToBoolean)
      dut.clock.step()
      up.evt.valid.poke(false.B)
      waitFor(up.rxRsp.valid.peek().litToBoolean)
      up.rxRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
      up.rxRsp.bits.txnID.expect(eventTxn.U)
      up.rxRsp.bits.tgtID.expect(2.U)
      up.rxRsp.bits.traceTag.expect(true.B)
      dut.clock.step(6)
      up.rxRsp.bits.txnID.expect(eventTxn.U)
      up.rxRsp.ready.poke(true.B)
      dut.clock.step()
      waitFor(dut.io.drained.peek().litToBoolean)
    }
  }
  }
}

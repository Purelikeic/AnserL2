package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class EvictSpec extends AnyFlatSpec with IndexedTreadleTester with Matchers {
  it should "finish at Evict with no Directory client and unchanged resident data" taggedAs(SlowTest) in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2,
      debugObservation = true)
    val address = BigInt("1000", 16)
    val payload = Seq(BigInt("123456789abcdef", 16), BigInt("fedcba987654321", 16))
    test(new L2Slice(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.prefetchTrain.ready.poke(true.B)
      dut.io.prefetchResp.ready.poke(true.B)
      dut.io.homeNodeId.poke(8.U)
      dut.io.sliceId.poke(0.U)
      dut.io.flush.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(false.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.vaddr.poke(0.U)
      dut.io.directorySet.poke(p.setOf(address).U)
      dut.io.directoryWay.poke(0.U)

      def waitFor(condition: => Boolean): Unit = {
        var cycles = 0
        while (!condition && cycles < 80) {
          dut.clock.step()
          cycles += 1
        }
        condition shouldBe true
      }
      def drained: Boolean = dut.io.resources.ready.peek().litToBoolean &&
        Seq(dut.io.resources.mshrs, dut.io.resources.responses, dut.io.resources.writebacks,
          dut.io.resources.requests, dut.io.resources.queues, dut.io.resources.pipeline,
          dut.io.resources.serializers, dut.io.resources.controllers, dut.io.resources.retryOwners,
          dut.io.resources.credits).forall(_.peek().litValue == 0)
      def checkLine(client: Boolean): Unit = {
        var found = 0
        for (way <- 0 until p.ways) {
          dut.io.directoryWay.poke(way.U)
          if (dut.io.directoryEntry.state.peek().litValue != 0 &&
              dut.io.directoryEntry.tag.peek().litValue == p.tagOf(address)) {
            found += 1
            dut.io.directoryEntry.state.expect(CacheState.SC.litValue.U)
            dut.io.directoryEntry.client.expect(client.B)
            dut.io.directoryEntry.clientState.expect((if (client) 1 else 0).U)
            if (client) dut.io.directoryEntry.clientID.expect(2.U)
            for (beat <- payload.indices) dut.io.dataStorageEntry.data(beat).expect(payload(beat).U)
            dut.io.dataStorageError.expect(false.B)
          }
        }
        found shouldBe 1
      }

      waitFor(dut.io.resetFinish.peek().litToBoolean)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke(address.U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(4.U)
      dut.io.req.bits.traceTag.poke(true.B)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.io.req.valid.poke(true.B)
      waitFor(dut.io.req.ready.peek().litToBoolean)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      waitFor(dut.io.downReq.valid.peek().litToBoolean)
      dut.io.downReq.bits.addr.expect(address.U)
      val txn = dut.io.downReq.bits.txnID.peek().litValue // Transport response identity only.
      dut.clock.step()

      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.srcID.poke(8.U)
      dut.io.downDat.bits.tgtID.poke(1.U)
      dut.io.downDat.bits.txnID.poke(txn.U)
      dut.io.downDat.bits.dbID.poke(9.U)
      dut.io.downDat.bits.homeNID.poke(8.U)
      dut.io.downDat.bits.resp.poke(1.U)
      dut.io.downDat.bits.respErr.poke(0.U)
      for (beat <- payload.indices) {
        dut.io.downDat.bits.dataID.poke((beat * 2).U)
        dut.io.downDat.bits.data.poke(payload(beat).U)
        dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(payload(beat)).U)
        dut.io.downDat.bits.poison.poke(0.U)
        dut.io.downDat.valid.poke(true.B)
        waitFor(dut.io.downDat.ready.peek().litToBoolean)
        dut.clock.step()
      }
      dut.io.downDat.valid.poke(false.B)
      waitFor(dut.io.upDat.valid.peek().litToBoolean)
      val dbid = dut.io.upDat.bits.dbID.peek().litValue // Upstream CompAck identity only.
      dut.io.upDat.ready.poke(true.B)
      for (beat <- payload.indices) {
        waitFor(dut.io.upDat.valid.peek().litToBoolean)
        dut.io.upDat.bits.txnID.expect(4.U)
        dut.io.upDat.bits.tgtID.expect(2.U)
        dut.io.upDat.bits.dataID.expect(beat.U)
        dut.io.upDat.bits.data.expect(payload(beat).U)
        dut.io.upDat.bits.traceTag.expect(true.B)
        dut.clock.step()
      }
      dut.io.upRspIn.bits.opcode.poke(CompactChiOpcode.Rsp.CompAck)
      dut.io.upRspIn.bits.srcID.poke(2.U)
      dut.io.upRspIn.bits.tgtID.poke(1.U)
      dut.io.upRspIn.bits.txnID.poke(dbid.U)
      dut.io.upRspIn.bits.traceTag.poke(true.B)
      dut.io.upRspIn.valid.poke(true.B)
      waitFor(dut.io.upRspIn.ready.peek().litToBoolean)
      dut.clock.step()
      dut.io.upRspIn.valid.poke(false.B)
      waitFor(drained)
      checkLine(client = true)

      dut.io.upRsp.ready.poke(false.B)
      dut.io.evt.bits.opcode.poke(CompactChiOpcode.Evt.Evict)
      dut.io.evt.bits.addr.poke(address.U)
      dut.io.evt.bits.srcID.poke(2.U)
      dut.io.evt.bits.tgtID.poke(1.U)
      dut.io.evt.bits.txnID.poke(5.U)
      dut.io.evt.bits.traceTag.poke(true.B)
      dut.io.evt.bits.wayValid.poke(false.B)
      dut.io.evt.valid.poke(true.B)
      waitFor(dut.io.evt.ready.peek().litToBoolean)
      dut.clock.step()
      dut.io.evt.valid.poke(false.B)
      waitFor(dut.io.upRsp.valid.peek().litToBoolean)
      for (_ <- 0 until 8) {
        dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.Comp)
        dut.io.upRsp.bits.txnID.expect(5.U)
        dut.io.upRsp.bits.tgtID.expect(2.U)
        dut.io.upRsp.bits.traceTag.expect(true.B)
        dut.io.upRsp.valid.expect(true.B)
        dut.io.upSnp.valid.expect(false.B)
        dut.io.downReq.valid.expect(false.B)
        checkLine(client = false)
        dut.clock.step()
      }
      dut.io.upRsp.ready.poke(true.B)
      dut.clock.step()
      waitFor(drained)
      // No later request/Snoop can conceal a stale client or repair the data.
      for (_ <- 0 until 20) {
        drained shouldBe true
        Seq(dut.io.upRsp.valid, dut.io.upDat.valid, dut.io.upSnp.valid,
          dut.io.downReq.valid, dut.io.downTxRsp.valid, dut.io.downTxDat.valid).foreach(_.expect(false.B))
        checkLine(client = false)
        dut.clock.step()
      }
    }
  }
}

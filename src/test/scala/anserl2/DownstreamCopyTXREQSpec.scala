package anserl2

import anserl2.chi.TXREQ
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class DownstreamCopyTXREQSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4)
  private def init(dut: TXREQ): Unit = {
    dut.io.pipeReq.valid.poke(false.B)
    dut.io.mshrReq.valid.poke(false.B)
    dut.io.out.ready.poke(false.B)
    dut.io.sliceId.poke(3.U)
    dut.io.l2NodeId.poke(1.U)
    dut.io.homeNodeId.poke(8.U)
    for (s <- dut.io.pipeStatusVec) s.valid.poke(false.B)
    for (task <- Seq(dut.io.pipeReq.bits, dut.io.mshrReq.bits)) {
      task.tag.poke(2.U)
      task.set.poke(3.U)
      task.chiOpcode.poke(0x07.U)
      task.allowRetry.poke(true.B)
      task.pCrdType.poke(0.U)
      task.memAttr.poke(13.U)
      task.expCompAck.poke(true.B)
    }
  }

  it should "map a TaskBundle into the reference request FIFO with full address and SAM routing" in {
    // SPEC: IHI0050E.b §13.9.1 and §13.10.17: REQ fields, ReadUnique=0x07.
    val d = ChiParams(sam = Seq(SamEntry(base = 0x1000,
      mask = ~BigInt(0x1000) & ((BigInt(1) << 48) - 1), nodeId = 20)))
    test(new TXREQ(d, p)) { dut =>
      init(dut)
      dut.io.pipeReq.bits.off.poke(32.U)
      dut.io.pipeReq.bits.txnID.poke(33.U)
      dut.io.pipeReq.bits.traceTag.poke(true.B)
      dut.io.pipeReq.bits.likelyShared.poke(true.B)
      dut.io.pipeReq.valid.poke(true.B)
      dut.io.pipeReq.ready.expect(true.B)
      dut.clock.step()
      dut.io.pipeReq.valid.poke(false.B)
      dut.io.pipeReq.bits.tag.poke(0.U)
      dut.io.pipeReq.bits.set.poke(0.U)
      for (_ <- 0 until 3) {
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.addr.expect(0x13c0.U)
        dut.io.out.bits.tgtID.expect(20.U)
        dut.io.out.bits.srcID.expect(1.U)
        dut.io.out.bits.txnID.expect(33.U)
        dut.io.out.bits.opcode.expect(0x07.U)
        dut.io.out.bits.size.expect(6.U)
        dut.io.out.bits.ns.expect(false.B)
        dut.io.out.bits.order.expect(0.U)
        dut.io.out.bits.memAttr.allocate.expect(true.B)
        dut.io.out.bits.memAttr.cacheable.expect(true.B)
        dut.io.out.bits.memAttr.device.expect(false.B)
        dut.io.out.bits.memAttr.ewa.expect(true.B)
        dut.io.out.bits.allowRetry.expect(true.B)
        dut.io.out.bits.pCrdType.expect(0.U)
        dut.io.out.bits.expCompAck.expect(true.B)
        dut.io.out.bits.likelyshared.expect(true.B)
        dut.io.out.bits.traceTag.expect(true.B)
        dut.clock.step()
      }
    }
  }

  it should "retain pipe priority and enqueue the pending MSHR request only on handshake" in {
    // Reference@101b795 TXREQ: one CHIREQ FIFO and pipe priority at enqueue.
    test(new TXREQ(ChiParams(), p)) { dut =>
      init(dut)
      dut.io.pipeReq.bits.txnID.poke(11.U)
      dut.io.mshrReq.bits.txnID.poke(22.U)
      dut.io.pipeReq.valid.poke(true.B)
      dut.io.mshrReq.valid.poke(true.B)
      dut.io.mshrReq.ready.expect(false.B)
      dut.clock.step()
      dut.io.pipeReq.valid.poke(false.B)
      dut.io.mshrReq.ready.expect(true.B)
      dut.clock.step()
      dut.io.mshrReq.valid.poke(false.B)
      dut.io.queued.expect(2.U)
      dut.io.out.ready.poke(true.B)
      for (id <- Seq(11, 22)) {
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.txnID.expect(id.U)
        dut.clock.step()
      }
      dut.io.out.valid.expect(false.B)
      dut.io.queued.expect(0.U)
    }
  }

  it should "reserve the pipeline slot and resume direct MSHR admission after a dequeue" in {
    // Reference reservation = FIFO count + the fixed s1 credit when all other
    // pipeline status entries are invalid. Three queued requests block MSHR.
    test(new TXREQ(ChiParams(), p)) { dut =>
      init(dut)
      dut.io.mshrReq.valid.poke(true.B)
      for (id <- 40 until 43) {
        dut.io.mshrReq.bits.txnID.poke(id.U)
        dut.io.mshrReq.ready.expect(true.B)
        dut.clock.step()
      }
      dut.io.mshrReq.bits.txnID.poke(43.U)
      dut.io.block.expect(true.B)
      dut.io.toReqArb.blockMSHRReqEntrance.expect(true.B)
      dut.io.mshrReq.ready.expect(false.B)
      dut.io.queued.expect(3.U)
      dut.io.out.ready.poke(true.B)
      var accepted = false
      var seen = Seq.empty[BigInt]
      for (_ <- 0 until 6) {
        if (dut.io.out.valid.peek().litToBoolean) seen :+= dut.io.out.bits.txnID.peek().litValue
        val fire = !accepted && dut.io.mshrReq.ready.peek().litToBoolean
        dut.clock.step()
        if (fire) {
          accepted = true
          dut.io.mshrReq.valid.poke(false.B)
        }
      }
      accepted shouldBe true
      seen shouldBe (40 until 44).map(BigInt(_))
      dut.io.queued.expect(0.U)
    }
  }
}

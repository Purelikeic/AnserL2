package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CHITXREQSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "arbitrate reserved pipeline requests before MSHRs and throttle at the queue watermark" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 4)
    test(new CHITXREQ(ChiParams(), p)) { dut =>
      for (i <- 0 until 5) dut.io.pipeStatusVec(i).valid.poke(false.B)
      dut.io.sliceId.poke(0.U)
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(8.U)
      dut.io.req.ready.poke(false.B)
      dut.io.pipeTask.valid.poke(true.B)
      dut.io.pipeTask.bits.txnID.poke(0.U)
      dut.io.pipeTask.bits.chiOpcode.poke(DownstreamOpcode.WriteBackFull)
      dut.io.pipeTask.bits.memAttr.poke(13.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.txnID.poke(1.U)
      dut.io.task.bits.chiOpcode.poke(DownstreamOpcode.ReadUnique)
      dut.io.task.bits.memAttr.poke(13.U)
      dut.io.pipeTask.ready.expect(true.B)
      dut.io.task.ready.expect(false.B)
      dut.clock.step()
      dut.io.pipeTask.valid.poke(false.B)
      dut.io.task.ready.expect(true.B)
      dut.clock.step()
      dut.io.task.bits.txnID.poke(2.U)
      dut.clock.step()
      dut.io.task.bits.txnID.poke(3.U)
      for (_ <- 0 until 5) {
        dut.io.block.expect(true.B)
        dut.io.task.ready.expect(false.B)
        dut.io.req.bits.txnID.expect(0.U)
        dut.io.req.bits.opcode.expect(DownstreamOpcode.WriteBackFull)
        dut.clock.step()
      }
      dut.io.req.ready.poke(true.B)
      var seen = Seq.empty[BigInt]
      var lastAccepted = false
      for (_ <- 0 until 6) {
        if (dut.io.req.valid.peek().litToBoolean) seen :+= dut.io.req.bits.txnID.peek().litValue
        if (dut.io.task.valid.peek().litToBoolean && dut.io.task.ready.peek().litToBoolean) lastAccepted = true
        dut.clock.step()
        if (lastAccepted) dut.io.task.valid.poke(false.B)
      }
      seen shouldBe Seq[BigInt](0, 1, 2, 3)
    }
  }

  it should "encode task address and request context" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val d = ChiParams()
    test(new CHITXREQ(d, p)) { dut =>
      dut.io.pipeTask.valid.poke(false.B)
      for (i <- 0 until 5) dut.io.pipeStatusVec(i).valid.poke(false.B)
      dut.io.sliceId.poke(2.U)
      dut.io.l2NodeId.poke(6.U)
      dut.io.homeNodeId.poke(11.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.tag.poke("h12345".U)
      dut.io.task.bits.set.poke(2.U)
      dut.io.task.bits.off.poke("h20".U)
      dut.io.task.bits.txnID.poke(7.U)
      dut.io.task.bits.tgtID.poke(11.U)
      dut.io.task.bits.chiOpcode.poke("h12".U)
      dut.io.task.bits.size.poke(5.U)
      dut.io.task.bits.memAttr.poke(13.U)
      dut.io.task.bits.expCompAck.poke(true.B)
      dut.io.task.bits.allowRetry.poke(true.B)
      dut.io.task.bits.pCrdType.poke(0.U)
      dut.io.req.ready.poke(false.B)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.req.valid.expect(true.B)
      dut.io.req.bits.srcID.expect(6.U)
      dut.io.req.bits.tgtID.expect(11.U)
      dut.io.req.bits.txnID.expect(7.U)
      dut.io.req.bits.opcode.expect("h12".U)
      dut.io.req.bits.addr.expect("h48d1680".U)
      dut.io.req.bits.size.expect(6.U)
      dut.io.req.bits.memAttr.allocate.expect(true.B)
      dut.io.req.bits.memAttr.cacheable.expect(true.B)
      dut.io.req.bits.memAttr.device.expect(false.B)
      dut.io.req.bits.memAttr.ewa.expect(true.B)
      dut.io.req.bits.expCompAck.expect(true.B)
      dut.io.req.bits.allowRetry.expect(true.B)
      dut.io.req.ready.poke(true.B)
      dut.clock.step()
      dut.io.req.valid.expect(false.B)
    }
  }

  it should "encode the reserved REQ opcodes without a guard" in {
    // WriteEvictFull/WriteUnique*/WriteBackPtl have no producer; the encoder must
    // still carry their full 7-bit codes so a future producer needs no TXREQ change.
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new CHITXREQ(ChiParams(), p)) { dut =>
      dut.io.pipeTask.valid.poke(false.B)
      for (i <- 0 until 5) dut.io.pipeStatusVec(i).valid.poke(false.B)
      dut.io.sliceId.poke(0.U)
      dut.io.l2NodeId.poke(6.U)
      dut.io.homeNodeId.poke(11.U)
      dut.io.req.ready.poke(true.B)
      for ((op, txn) <- Seq(DownstreamOpcode.WriteEvictFull, DownstreamOpcode.WriteUniquePtl,
        DownstreamOpcode.WriteUniqueFull, DownstreamOpcode.WriteBackPtl).zipWithIndex) {
        dut.io.task.valid.poke(true.B)
        dut.io.task.bits.txnID.poke(txn.U)
        dut.io.task.bits.chiOpcode.poke(op)
        dut.io.task.bits.allowRetry.poke(true.B)
        dut.io.task.bits.pCrdType.poke(0.U)
        dut.clock.step()
        dut.io.task.valid.poke(false.B)
        dut.io.req.valid.expect(true.B)
        dut.io.req.bits.opcode.expect(op)
        dut.io.req.bits.txnID.expect(txn.U)
        dut.io.req.bits.ns.expect(false.B)
        dut.io.req.bits.order.expect(0.U)
        dut.clock.step()
      }
    }
  }

  it should "select the TgtID from the SAM by restored address" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    // Tag bit 30 is address bit 40 in this geometry (see the encode test above).
    val d = ChiParams(sam = Seq(SamEntry(base = BigInt(1) << 40, mask = (BigInt(1) << 40) - 1, nodeId = 20)))
    test(new CHITXREQ(d, p)) { dut =>
      dut.io.pipeTask.valid.poke(false.B)
      for (i <- 0 until 5) dut.io.pipeStatusVec(i).valid.poke(false.B)
      dut.io.sliceId.poke(2.U)
      dut.io.l2NodeId.poke(6.U)
      dut.io.homeNodeId.poke(11.U)
      dut.io.req.ready.poke(true.B)
      for ((tag, tgt) <- Seq((BigInt(1) << 30, 20), (BigInt(0x12345), 11))) {
        dut.io.task.valid.poke(true.B)
        dut.io.task.bits.tag.poke(tag.U)
        dut.io.task.bits.set.poke(2.U)
        dut.io.task.bits.chiOpcode.poke(DownstreamOpcode.ReadUnique)
        dut.io.task.bits.allowRetry.poke(true.B)
        dut.io.task.bits.pCrdType.poke(0.U)
        dut.clock.step()
        dut.io.task.valid.poke(false.B)
        dut.io.req.valid.expect(true.B)
        dut.io.req.bits.tgtID.expect(tgt.U)
        dut.clock.step()
      }
    }
  }
}

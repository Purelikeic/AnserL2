package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SnoopChannelSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "decode a downstream Snoop into an internal task" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val d = ChiParams()
    test(new CHIRXSNP(d, p)) { dut =>
      dut.io.snp.valid.poke(true.B)
      dut.io.snp.bits.addr.poke((BigInt("12345678000", 16) >> 3).U)
      dut.io.snp.bits.srcID.poke(7.U)
      dut.io.snp.bits.txnID.poke(9.U)
      dut.io.snp.bits.opcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.snp.bits.fwdNID.poke(11.U)
      dut.io.snp.bits.fwdTxnID.poke(13.U)
      dut.io.snp.bits.retToSrc.poke(true.B)
      dut.io.task.ready.poke(true.B)
      for (i <- 0 until p.mshrCount) {
        dut.io.msInfo(i).valid.poke(false.B)
      }
      dut.clock.step()
      dut.io.snp.valid.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.channel.expect(TaskChannel.Snp)
      dut.io.task.bits.srcID.expect(7.U)
      dut.io.task.bits.txnID.expect(9.U)
      dut.io.task.bits.chiOpcode.expect(DownstreamSnoopOpcode.SnpShared)
      dut.io.task.bits.fwdNID.expect(11.U)
      dut.io.task.bits.fwdTxnID.expect(13.U)
      dut.io.task.bits.retToSrc.expect(true.B)
    }
  }

  it should "reject the reserved SnpDVMOp at the Snoop boundary" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    assertThrows[ChiselAssertionError] {
      test(new CHIRXSNP(ChiParams(), p)) { dut =>
        for (i <- 0 until p.mshrCount) dut.io.msInfo(i).valid.poke(false.B)
        dut.io.task.ready.poke(false.B)
        dut.io.snp.valid.poke(true.B)
        dut.io.snp.bits.opcode.poke(DownstreamSnoopOpcode.SnpDVMOp)
        dut.clock.step(2)
      }
    }
  }

  it should "hold a Snoop for a line pending WriteBackFull drain" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val d = ChiParams()
    test(new CHIRXSNP(d, p)) { dut =>
      val lineAddr = BigInt("12345678000", 16)
      dut.io.snp.valid.poke(true.B)
      dut.io.snp.bits.addr.poke((lineAddr >> 3).U)
      dut.io.snp.bits.srcID.poke(7.U)
      dut.io.snp.bits.txnID.poke(9.U)
      dut.io.snp.bits.opcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.task.ready.poke(true.B)
      for (i <- 0 until p.mshrCount) {
        dut.io.msInfo(i).valid.poke(false.B)
      }
      for (i <- 0 until p.wbbReserved) {
        dut.io.wbbInfo(i).valid.poke(false.B)
        dut.io.wbbInfo(i).bits.set.poke(0.U)
        dut.io.wbbInfo(i).bits.tag.poke(0.U)
      }
      dut.clock.step()
      dut.io.snp.valid.poke(false.B)
      // the flit is queued and unblocked
      dut.io.task.valid.expect(true.B)
      // a live WriteBackFull context owns this exact line: hold the Snoop
      dut.io.wbbInfo(0).valid.poke(true.B)
      dut.io.wbbInfo(0).bits.set.poke(p.setOf(lineAddr).U)
      dut.io.wbbInfo(0).bits.tag.poke(p.tagOf(lineAddr).U)
      dut.io.task.valid.expect(false.B)
      dut.clock.step()
      dut.io.task.valid.expect(false.B)
      // drained: the Snoop proceeds against fresh DataStorage data
      dut.io.wbbInfo(0).valid.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.txnID.expect(9.U)
    }
  }

  it should "nest against a dirty victim and hold its snapshot under backpressure" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new CHIRXSNP(ChiParams(), p)) { dut =>
      dut.io.snp.valid.poke(false.B)
      dut.io.task.ready.poke(false.B)
      for (i <- 0 until p.mshrCount) dut.io.msInfo(i).valid.poke(false.B)
      for (i <- 0 until p.wbbReserved) dut.io.wbbInfo(i).valid.poke(false.B)
      val info = dut.io.msInfo(1)
      info.valid.poke(true.B)
      info.bits.set.poke(0.U)
      info.bits.tag.poke(3.U)
      info.bits.metaTag.poke("h55".U)
      info.bits.meta.state.poke(CacheState.UD)
      info.bits.dirHit.poke(false.B)
      info.bits.wReplResp.poke(true.B)
      info.bits.wRsnoopAckLast.poke(true.B)
      info.bits.wVictimResp.poke(false.B)
      info.bits.sCmoResp.poke(true.B)
      info.bits.replaceData.poke(true.B)
      info.bits.way.poke(1.U)
      dut.clock.step()
      dut.io.snp.valid.poke(true.B)
      dut.io.snp.bits.addr.poke(((BigInt(0x55) << 10) >> 3).U)
      dut.io.snp.bits.opcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.snp.bits.txnID.poke(9.U)
      dut.clock.step()
      dut.io.snp.valid.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.snpHitVictim.expect(true.B)
      dut.io.task.bits.snpHitVictimIdx.expect(1.U)
      dut.io.task.bits.snpHitVictimWithData.expect(true.B)
      dut.io.nestedPending.valid.expect(true.B)
      dut.clock.step() // snapshot is now held
      info.bits.meta.state.poke(CacheState.SC)
      info.bits.replaceData.poke(false.B)
      for (_ <- 0 until 4) {
        dut.io.task.valid.expect(true.B)
        dut.io.task.bits.snpHitVictimMeta.state.expect(3.U)
        dut.io.task.bits.snpHitVictimWithData.expect(true.B)
        dut.clock.step()
      }
      dut.io.task.ready.poke(true.B)
      dut.clock.step()
      dut.io.task.valid.expect(false.B)
    }
  }

  it should "hold an upstream Compact CHI Snoop under backpressure" in {
    val c = CompactChiParams()
    test(new CCHITXSNP(c)) { dut =>
      dut.io.l2NodeId.poke(3.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.address.poke("h12345678000".U)
      dut.io.task.bits.chiOpcode.poke(CompactChiOpcode.Snp.SnpToInvalid)
      dut.io.task.bits.targetID.poke(5.U)
      dut.io.task.bits.snoopTxnID.poke(7.U)
      dut.io.snp.ready.poke(false.B)
      dut.io.snp.valid.expect(true.B)
      dut.io.task.ready.expect(false.B)
      dut.io.snp.bits.srcID.expect(3.U)
      dut.io.snp.bits.tgtID.expect(5.U)
      dut.io.snp.bits.txnID.expect(7.U)
      dut.io.snp.bits.addr.expect((BigInt("12345678000", 16) >> 3).U)
      dut.clock.step()
      dut.io.snp.bits.txnID.expect(7.U)
      dut.io.snp.ready.poke(true.B)
      dut.io.task.ready.expect(true.B)
    }
  }

  it should "encode an Issue E.b Snoop response" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val d = ChiParams()
    test(new CHITXRSP(d, p)) { dut =>
      dut.io.l2NodeId.poke(4.U)
      dut.io.task.valid.poke(true.B)
      dut.io.mshrRsp.valid.poke(false.B)
      dut.io.task.bits.srcID.poke(6.U)
      dut.io.task.bits.txnID.poke(8.U)
      dut.io.task.bits.chiOpcode.poke(DownstreamResponseOpcode.SnpResp)
      dut.io.task.bits.resp.poke(1.U)
      dut.io.rsp.ready.poke(false.B)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.rsp.valid.expect(true.B)
      dut.io.rsp.bits.srcID.expect(4.U)
      dut.io.rsp.bits.tgtID.expect(6.U)
      dut.io.rsp.bits.txnID.expect(8.U)
      dut.io.rsp.bits.opcode.expect(DownstreamResponseOpcode.SnpResp)
      dut.io.rsp.bits.resp.expect(1.U)
      dut.io.rsp.ready.poke(true.B)
      dut.clock.step()
      dut.io.rsp.valid.expect(false.B)
    }
  }
}

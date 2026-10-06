package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SnoopChannelSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "decode a downstream Snoop into an internal task" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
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

  it should "hold a Snoop for a line pending WriteBackFull drain" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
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
      dut.io.wbbInfo(0).bits.set.poke(((lineAddr >> 6) & 0x3).U)
      dut.io.wbbInfo(0).bits.tag.poke((lineAddr >> 8).U)
      dut.io.task.valid.expect(false.B)
      dut.clock.step()
      dut.io.task.valid.expect(false.B)
      // drained: the Snoop proceeds against fresh DataStorage data
      dut.io.wbbInfo(0).valid.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.txnID.expect(9.U)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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

package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CCHITXRSPSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "hold and encode a WriteBackFull completion" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams()
    test(new CCHITXRSP(c, p)) { dut =>
      dut.io.l2NodeId.poke(6.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.opcode.poke(InternalOpcode.WriteBackFull)
      dut.io.task.bits.srcID.poke(2.U)
      dut.io.task.bits.txnID.poke(8.U)
      dut.io.task.bits.dbID.poke(11.U)
      dut.io.task.bits.upstreamTraceTag.poke(true.B)
      dut.io.task.bits.traceTag.poke(false.B)
      dut.io.task.bits.denied.poke(false.B)
      dut.io.rsp.ready.poke(false.B)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.rsp.valid.expect(true.B)
      dut.io.rsp.bits.opcode.expect(CompactChiOpcode.Rsp.CompDBIDResp)
      dut.io.rsp.bits.tgtID.expect(2.U)
      dut.io.rsp.bits.srcID.expect(6.U)
      dut.io.rsp.bits.dbID.expect(11.U)
      dut.io.rsp.bits.traceTag.expect(true.B)
      dut.clock.step()
      dut.io.rsp.bits.opcode.expect(CompactChiOpcode.Rsp.CompDBIDResp)
      dut.io.rsp.ready.poke(true.B)
      dut.clock.step()
      dut.io.rsp.valid.expect(false.B)
    }
  }

  it should "encode CMO and CompStash response opcodes" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams()
    test(new CCHITXRSP(c, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.rsp.ready.poke(true.B)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.opcode.poke(InternalOpcode.CleanInvalid)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.rsp.bits.opcode.expect(CompactChiOpcode.Rsp.CompCMO)
      dut.clock.step()

      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.task.bits.expCompStash.poke(true.B)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.rsp.bits.opcode.expect(CompactChiOpcode.Rsp.CompStash)
    }
  }
}

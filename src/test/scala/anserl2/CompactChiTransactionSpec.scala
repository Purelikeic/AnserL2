package anserl2

import anserl2.compactchi.CompactChiTransaction
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class CompactChiTransactionHarness(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val task = Input(new TaskBundle(p))
    val dir = Input(new DirResult(p))
    val cls = Output(new compactchi.CompactChiTransactionClass)
  })
  io.cls := CompactChiTransaction.classify(io.task, io.dir)
}

class CompactChiTransactionSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "classify cache miss, permission upgrade, and victim obligations" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new CompactChiTransactionHarness(p)) { dut =>
      dut.io.task.channel.poke(TaskChannel.Req)
      dut.io.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.task.cmoAll.poke(false.B)
      dut.io.dir.hit.poke(false.B)
      dut.io.dir.meta.state.poke(CacheState.I)
      dut.io.cls.isRequest.expect(true.B)
      dut.io.cls.isRead.expect(true.B)
      dut.io.cls.needsDownstreamTxReq.expect(true.B)
      dut.io.cls.needsDownstreamData.expect(true.B)
      dut.io.cls.needsUpstreamCompData.expect(true.B)
      dut.io.cls.needsUpstreamCompAck.expect(true.B)

      dut.io.task.opcode.poke(InternalOpcode.MakeUnique)
      dut.io.dir.hit.poke(true.B)
      dut.io.dir.meta.state.poke(CacheState.SC)
      dut.io.cls.needsDownstreamTxReq.expect(true.B)
      dut.io.cls.needsDownstreamData.expect(false.B)
      dut.io.cls.needsUpstreamCompData.expect(false.B)
      dut.io.cls.needsUpstreamCompAck.expect(true.B)

      dut.io.task.sendVictimReq.poke(true.B)
      dut.io.cls.needsVictimReq.expect(true.B)
    }
  }
}

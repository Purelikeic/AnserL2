package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class RequestArbSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def init(dut: RequestArb, p: CacheParams): Unit = {
    dut.io.reqTask.valid.poke(false.B)
    dut.io.evtTask.valid.poke(false.B)
    dut.io.snpTask.valid.poke(false.B)
    dut.io.mshrTask.valid.poke(false.B)
    dut.io.dirRead_s1.ready.poke(true.B)
    dut.io.fromMSHRCtl.blockREQ.poke(false.B)
    dut.io.fromMSHRCtl.blockEVT.poke(false.B)
    dut.io.fromMSHRCtl.blockSNP.poke(false.B)
    dut.io.fromMSHRCtl.blockMSHR.poke(false.B)
    dut.io.fromMSHRCtl.blockCmo.poke(false.B)
    dut.io.fromMainPipe.blockREQ.poke(false.B)
    dut.io.fromMainPipe.blockEVT.poke(false.B)
    dut.io.fromMainPipe.blockSNP.poke(false.B)
    dut.io.fromMainPipe.blockMSHR.poke(false.B)
    dut.io.fromMainPipe.blockCmo.poke(false.B)
    dut.io.fromUpTXRSP.poke(false.B)
    dut.io.fromUpTXDAT.poke(false.B)
    dut.io.fromDownTXREQ.poke(false.B)
    dut.io.fromDownTXRSP.poke(false.B)
    dut.io.fromDownTXDAT.poke(false.B)
    for (i <- 0 until p.mshrCount) {
      dut.io.msInfo(i).valid.poke(false.B)
    }
  }

  it should "choose EVT over SNP and REQ" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(3)
      dut.io.evtTask.bits.channel.poke(TaskChannel.Evt)
      dut.io.evtTask.bits.opcode.poke(InternalOpcode.Evict)
      dut.io.evtTask.bits.set.poke(1.U)
      dut.io.evtTask.bits.wayMask.poke("b11".U)
      dut.io.snpTask.bits.channel.poke(TaskChannel.Snp)
      dut.io.snpTask.bits.set.poke(1.U)
      dut.io.snpTask.bits.wayMask.poke("b11".U)
      dut.io.reqTask.bits.channel.poke(TaskChannel.Req)
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.reqTask.bits.set.poke(1.U)
      dut.io.reqTask.bits.wayMask.poke("b11".U)
      dut.io.evtTask.valid.poke(true.B)
      dut.io.snpTask.valid.poke(true.B)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.evtTask.ready.expect(true.B)
      dut.io.snpTask.ready.expect(false.B)
      dut.io.reqTask.ready.expect(false.B)
      dut.clock.step()
      dut.io.taskInfo_s1.valid.expect(true.B)
      dut.io.taskInfo_s1.bits.channel.expect(TaskChannel.Evt)
    }
  }

  it should "allow EVT to proceed while only REQ is capacity blocked" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(3)
      dut.io.fromMSHRCtl.blockREQ.poke(true.B)
      dut.io.evtTask.valid.poke(true.B)
      dut.io.evtTask.bits.channel.poke(TaskChannel.Evt)
      dut.io.evtTask.bits.opcode.poke(InternalOpcode.Evict)
      dut.io.evtTask.bits.wayMask.poke("b11".U)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.reqTask.bits.channel.poke(TaskChannel.Req)
      dut.io.reqTask.bits.wayMask.poke("b11".U)
      dut.io.evtTask.ready.expect(true.B)
      dut.io.reqTask.ready.expect(false.B)
    }
  }

  it should "accept an MSHR replay before a same-cycle ordinary request" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(3)
      dut.io.mshrTask.bits.channel.poke(TaskChannel.Req)
      dut.io.mshrTask.bits.mshrTask.poke(true.B)
      dut.io.mshrTask.bits.refill.poke(true.B)
      dut.io.mshrTask.bits.mshrId.poke(1.U)
      dut.io.mshrTask.bits.set.poke(0.U)
      dut.io.mshrTask.bits.wayMask.poke("b11".U)
      dut.io.reqTask.bits.channel.poke(TaskChannel.Req)
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.reqTask.bits.set.poke(0.U)
      dut.io.reqTask.bits.wayMask.poke("b11".U)
      dut.io.mshrTask.valid.poke(true.B)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.mshrTask.ready.expect(true.B)
      dut.io.reqTask.ready.expect(false.B)
      dut.clock.step()
      dut.io.mshrTask.valid.poke(false.B)
      dut.io.reqTask.valid.poke(false.B)
      var sawReplay = false
      var sawRefillRead = false
      for (_ <- 0 until 4) {
        sawReplay = sawReplay || dut.io.taskToPipe_s2.valid.peek().litToBoolean
        sawRefillRead = sawRefillRead || dut.io.refillBufRead_s2.valid.peek().litToBoolean
        dut.clock.step()
      }
      sawReplay shouldBe true
      sawRefillRead shouldBe true
    }
  }
}

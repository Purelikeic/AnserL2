package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class DirectorySpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def clearInputs(dut: Directory, p: CacheParams): Unit = {
    dut.io.read.valid.poke(false.B)
    dut.io.metaWReq.valid.poke(false.B)
    dut.io.tagWReq.valid.poke(false.B)
    for (i <- 0 until p.mshrCount) {
      dut.io.msInfo(i).valid.poke(false.B)
      dut.io.msInfo(i).bits.set.poke(0.U)
      dut.io.msInfo(i).bits.way.poke(0.U)
      dut.io.msInfo(i).bits.blockRefill.poke(false.B)
      dut.io.msInfo(i).bits.dirHit.poke(false.B)
      dut.io.msInfo(i).bits.willFree.poke(false.B)
    }
  }

  it should "reuse the reserved victim way for final installation" in {
    val p = CacheParams(sets = 2, ways = 2, mshrCount = 2)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      for (way <- 0 until 2) {
        dut.io.metaWReq.valid.poke(true.B)
        dut.io.metaWReq.bits.set.poke(1.U)
        dut.io.metaWReq.bits.way.poke(way.U)
        dut.io.metaWReq.bits.meta.state.poke(CacheState.UD)
        dut.io.tagWReq.valid.poke(true.B)
        dut.io.tagWReq.bits.set.poke(1.U)
        dut.io.tagWReq.bits.way.poke(way.U)
        dut.io.tagWReq.bits.tag.poke((11 + way).U)
        dut.clock.step()
      }
      clearInputs(dut, p)
      dut.io.msInfo(0).valid.poke(true.B)
      dut.io.msInfo(0).bits.set.poke(1.U)
      dut.io.msInfo(0).bits.way.poke(0.U)
      dut.io.msInfo(0).bits.blockRefill.poke(true.B)
      dut.io.msInfo(0).bits.wReplResp.poke(true.B)
      dut.io.msInfo(0).bits.metaTag.poke(11.U)
      dut.io.msInfo(0).bits.meta.state.poke(CacheState.SC)
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.set.poke(1.U)
      dut.io.read.bits.tag.poke(13.U)
      dut.io.read.bits.wayMask.poke(3.U)
      dut.io.read.bits.refill.poke(true.B)
      dut.io.read.bits.mshrId.poke(0.U)
      dut.clock.step()
      dut.io.read.valid.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.expect(true.B)
      dut.io.replResp.bits.retry.expect(false.B)
      dut.io.replResp.bits.way.expect(0.U)
      dut.io.replResp.bits.tag.expect(11.U)
    }
  }

  it should "reserve the directory read port for s3 replacement updates only on eligible accesses" in {
    val p = CacheParams(sets = 2, ways = 2, mshrCount = 2)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      dut.io.metaWReq.valid.poke(true.B)
      dut.io.metaWReq.bits.set.poke(0.U)
      dut.io.metaWReq.bits.way.poke(0.U)
      dut.io.metaWReq.bits.meta.state.poke(CacheState.UC)
      dut.io.tagWReq.valid.poke(true.B)
      dut.io.tagWReq.bits.set.poke(0.U)
      dut.io.tagWReq.bits.way.poke(0.U)
      dut.io.tagWReq.bits.tag.poke(123.U)
      dut.clock.step()
      clearInputs(dut, p)
      for ((channel, opcode, update) <- Seq(
        (TaskChannel.Req, InternalOpcode.ReadShared, true),
        (TaskChannel.Req, InternalOpcode.ReadOnce, false),
        (TaskChannel.Snp, InternalOpcode.Snoop, false),
        (TaskChannel.Evt, InternalOpcode.WriteBackFull, true))) {
        dut.io.read.valid.poke(true.B)
        dut.io.read.bits.channel.poke(channel)
        dut.io.read.bits.opcode.poke(opcode)
        dut.io.read.bits.set.poke(0.U)
        dut.io.read.bits.tag.poke(123.U)
        dut.io.read.bits.wayMask.poke(3.U)
        dut.io.read.ready.expect(true.B)
        dut.clock.step()
        dut.io.read.valid.poke(false.B)
        dut.clock.step()
        dut.io.resp.valid.expect(true.B)
        dut.io.read.ready.expect((!update).B)
        dut.clock.step()
        dut.io.read.ready.expect(true.B)
      }
    }
  }

  it should "report a hit only for a valid directory state" in {
    val p = CacheParams(sets = 4, ways = 4, lineBytes = 8, beatBytes = 4)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      dut.io.metaWReq.valid.poke(true.B)
      dut.io.metaWReq.bits.set.poke(2.U)
      dut.io.metaWReq.bits.way.poke(1.U)
      dut.io.metaWReq.bits.meta.state.poke(CacheState.UC)
      dut.io.metaWReq.bits.meta.client.poke(true.B)
      dut.io.tagWReq.valid.poke(true.B)
      dut.io.tagWReq.bits.set.poke(2.U)
      dut.io.tagWReq.bits.way.poke(1.U)
      dut.io.tagWReq.bits.tag.poke("h123".U)
      dut.clock.step()

      clearInputs(dut, p)
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.set.poke(2.U)
      dut.io.read.bits.tag.poke("h123".U)
      dut.io.read.bits.wayMask.poke("b1111".U)
      dut.io.read.bits.refill.poke(false.B)
      dut.clock.step()
      dut.io.read.valid.poke(false.B)
      dut.clock.step()
      dut.io.resp.valid.expect(true.B)
      dut.io.resp.bits.hit.expect(true.B)
      dut.io.resp.bits.way.expect(1.U)
      dut.io.resp.bits.meta.state.expect(CacheState.UC)
    }
  }

  it should "align back-to-back reads with their individual s3 results" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      for (set <- 0 until 2) {
        dut.io.metaWReq.valid.poke(true.B)
        dut.io.metaWReq.bits.set.poke(set.U)
        dut.io.metaWReq.bits.way.poke(0.U)
        dut.io.metaWReq.bits.meta.state.poke(CacheState.UC)
        dut.io.tagWReq.valid.poke(true.B)
        dut.io.tagWReq.bits.set.poke(set.U)
        dut.io.tagWReq.bits.way.poke(0.U)
        dut.io.tagWReq.bits.tag.poke((set + 1).U)
        dut.clock.step()
      }
      clearInputs(dut, p)
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.refill.poke(false.B)
      dut.io.read.bits.wayMask.poke(3.U)
      dut.io.read.bits.set.poke(0.U)
      dut.io.read.bits.tag.poke(1.U)
      dut.clock.step()
      dut.io.read.bits.set.poke(1.U)
      dut.io.read.bits.tag.poke(2.U)
      dut.clock.step()
      dut.io.resp.valid.expect(true.B)
      dut.io.resp.bits.set.expect(0.U)
      dut.io.resp.bits.tag.expect(1.U)
      dut.io.resp.bits.hit.expect(true.B)
      dut.io.read.valid.poke(false.B)
      dut.clock.step()
      dut.io.resp.valid.expect(true.B)
      dut.io.resp.bits.set.expect(1.U)
      dut.io.resp.bits.tag.expect(2.U)
      dut.io.resp.bits.hit.expect(true.B)
      dut.clock.step()
      dut.io.resp.valid.expect(false.B)
    }
  }

  it should "retry a refill when every allowed way is held by an MSHR" in {
    val p = CacheParams(sets = 2, ways = 4, lineBytes = 8, beatBytes = 4, mshrCount = 4)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      for (way <- 0 until p.ways) {
        dut.io.msInfo(way).valid.poke(true.B)
        dut.io.msInfo(way).bits.set.poke(1.U)
        dut.io.msInfo(way).bits.way.poke(way.U)
        dut.io.msInfo(way).bits.blockRefill.poke(true.B)
      }
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.set.poke(1.U)
      dut.io.read.bits.tag.poke("h44".U)
      dut.io.read.bits.wayMask.poke("b1111".U)
      dut.io.read.bits.refill.poke(true.B)
      dut.io.read.bits.mshrId.poke(2.U)
      dut.clock.step()
      dut.io.read.valid.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.expect(true.B)
      dut.io.replResp.bits.retry.expect(true.B)
      dut.io.replResp.bits.mshrId.expect(2.U)
    }
  }
}

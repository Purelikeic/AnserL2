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
    dut.io.fromDownDCT.poke(false.B)
    dut.io.fromUpResp.poke(false.B)
    dut.io.fromPrefetchResp.poke(false.B)
    dut.io.replayTxBlock.poke(0.U)
    for (i <- 0 until p.mshrCount) {
      dut.io.msInfo(i).valid.poke(false.B)
    }
  }

  it should "reserve feedback capacity for prefetch tasks without blocking ordinary demand" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(4)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.reqTask.bits.channel.poke(TaskChannel.Req)
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.reqTask.bits.pftResp.poke(true.B)
      dut.io.reqTask.bits.set.poke(1.U)
      dut.io.reqTask.bits.wayMask.poke(3.U)
      dut.io.fromPrefetchResp.poke(true.B)
      dut.io.reqTask.ready.expect(false.B)
      dut.io.dirRead_s1.valid.expect(false.B)
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.reqTask.bits.pftResp.poke(false.B)
      dut.io.reqTask.ready.expect(true.B)
      dut.io.dirRead_s1.valid.expect(true.B)
    }
  }

  it should "choose EVT over SNP and REQ" in {
    val p = CacheParams(capacityBytes = 128, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2)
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
      dut.io.taskInfo_s1.valid.expect(true.B)
      dut.io.taskInfo_s1.bits.channel.expect(TaskChannel.Evt)
      dut.clock.step()
      dut.io.evtTask.valid.poke(false.B)
      dut.io.snpTask.valid.poke(false.B)
      dut.io.reqTask.valid.poke(false.B)
      dut.clock.step()
      dut.io.taskToPipe_s2.valid.expect(true.B)
      dut.io.taskToPipe_s2.bits.channel.expect(TaskChannel.Evt)
    }
  }

  it should "allow EVT to proceed while only REQ is capacity blocked" in {
    val p = CacheParams(capacityBytes = 128, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2)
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

  it should "insert MCP2 spacing for demands while admitting light prefetches to different sets" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(5)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.reqTask.bits.channel.poke(TaskChannel.Req)
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.reqTask.bits.mshrTask.poke(false.B)
      dut.io.reqTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.reqTask.ready.expect(false.B)
      dut.clock.step()
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.reqTask.bits.set.poke(1.U)
      dut.io.reqTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.reqTask.bits.set.poke(2.U)
      dut.io.reqTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.reqTask.bits.set.poke(3.U)
      dut.io.reqTask.ready.expect(true.B)
    }
  }

  it should "only use a data cooldown for an eligible initial stash" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(5)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.reqTask.bits.channel.poke(TaskChannel.Req)
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.reqTask.bits.set.poke(0.U)
      dut.io.reqTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.reqTask.bits.set.poke(1.U)
      dut.io.reqTask.ready.expect(false.B)
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.dirRead_s1.ready.poke(false.B)
      dut.io.reqTask.ready.expect(false.B)
      dut.io.dirRead_s1.ready.poke(true.B)
      dut.io.reqTask.bits.set.poke(0.U)
      dut.io.reqTask.ready.expect(false.B)
      dut.io.reqTask.bits.set.poke(1.U)
      dut.io.reqTask.bits.mshrTask.poke(true.B)
      dut.io.reqTask.ready.expect(false.B)
      dut.io.reqTask.bits.mshrTask.poke(false.B)
      dut.io.evtTask.valid.poke(true.B)
      dut.io.evtTask.bits.set.poke(2.U)
      dut.io.evtTask.ready.expect(false.B)
      dut.io.reqTask.ready.expect(false.B)
      dut.io.evtTask.valid.poke(false.B)
      dut.io.reqTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.reqTask.bits.set.poke(2.U)
      dut.io.reqTask.ready.expect(true.B)
    }
  }

  it should "hold same-set admission until the earlier directory snapshot reaches s3" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(3)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.reqTask.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.reqTask.bits.set.poke(0.U)
      dut.io.reqTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.reqTask.ready.expect(false.B)
      dut.clock.step()
      dut.io.reqTask.ready.expect(false.B)
      dut.clock.step()
      dut.io.reqTask.ready.expect(true.B)
    }
  }

  it should "recheck a held ordinary Snoop against newly reserved victim ownership" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(3)
      dut.io.snpTask.valid.poke(true.B)
      dut.io.snpTask.bits.set.poke(0.U)
      dut.io.snpTask.bits.tag.poke(3.U)
      dut.io.snpTask.bits.channel.poke(TaskChannel.Snp)
      dut.io.msInfo(0).valid.poke(true.B)
      dut.io.msInfo(0).bits.set.poke(0.U)
      dut.io.msInfo(0).bits.tag.poke(4.U)
      dut.io.msInfo(0).bits.metaTag.poke(3.U)
      dut.io.msInfo(0).bits.meta.state.poke(CacheState.SC)
      dut.io.msInfo(0).bits.wReplResp.poke(true.B)
      dut.io.snpTask.ready.expect(false.B)
      dut.clock.step(3)
      dut.io.snpTask.ready.expect(false.B)
      dut.io.msInfo(0).valid.poke(false.B)
      dut.io.snpTask.ready.expect(true.B)
    }
  }

  it should "snapshot current nested ownership only when the pipeline accepts it" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(3)
      dut.io.snpTask.valid.poke(true.B)
      dut.io.snpTask.bits.channel.poke(TaskChannel.Snp)
      dut.io.snpTask.bits.snpHitVictim.poke(true.B)
      dut.io.snpTask.bits.snpHitVictimIdx.poke(0.U)
      dut.io.snpTask.bits.snpHitVictimMeta.state.poke(1.U)
      dut.io.msInfo(0).valid.poke(true.B)
      dut.io.msInfo(0).bits.meta.state.poke(CacheState.UD)
      dut.io.msInfo(0).bits.replaceData.poke(true.B)
      dut.io.msInfo(0).bits.way.poke(1.U)
      dut.io.snpTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.snpTask.valid.poke(false.B)
      dut.clock.step()
      dut.io.taskToPipe_s2.valid.expect(true.B)
      dut.io.taskToPipe_s2.bits.snpHitVictimMeta.state.expect(3.U)
      dut.io.taskToPipe_s2.bits.snpHitVictimWithData.expect(true.B)
      dut.io.taskToPipe_s2.bits.way.expect(1.U)
    }
  }

  it should "let a response-only event bypass an unrelated blocked data task" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(3)
      dut.io.evtTask.valid.poke(true.B)
      dut.io.evtTask.bits.channel.poke(TaskChannel.Evt)
      dut.io.evtTask.bits.txTarget.poke((1 << TxTarget.CchiRsp).U)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.reqTask.bits.channel.poke(TaskChannel.Req)
      dut.io.reqTask.bits.txTarget.poke((1 << TxTarget.CchiDat).U)
      dut.io.fromUpTXDAT.poke(true.B)
      dut.io.evtTask.ready.expect(true.B)
      dut.io.reqTask.ready.expect(false.B)
    }
  }

  it should "bypass an event blocked by its destination before choosing priority" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(3)
      dut.io.evtTask.valid.poke(true.B)
      dut.io.evtTask.bits.channel.poke(TaskChannel.Evt)
      dut.io.evtTask.bits.txTarget.poke((1 << TxTarget.CchiRsp).U)
      dut.io.reqTask.valid.poke(true.B)
      dut.io.reqTask.bits.channel.poke(TaskChannel.Req)
      dut.io.reqTask.bits.txTarget.poke((1 << TxTarget.CchiDat).U)
      dut.io.fromUpTXRSP.poke(true.B)
      dut.io.evtTask.ready.expect(false.B)
      dut.io.reqTask.ready.expect(true.B)
    }
  }

  it should "attribute snapshot replay wait to the busy directory" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, observeReplayStalls = true)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(p.sets + 1)
      val wait = dut.io.snapshotReplayDirectoryWait.get
      dut.io.dirRead_s1.ready.poke(false.B)
      wait.expect(false.B)
      dut.io.mshrTask.bits.mshrTask.poke(true.B)
      dut.io.mshrTask.bits.useMetaSnapshot.poke(true.B)
      dut.io.mshrTask.valid.poke(true.B)
      dut.io.mshrTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.mshrTask.valid.poke(false.B)
      wait.expect(true.B)
      dut.io.dirRead_s1.valid.expect(false.B)
      dut.io.dirRead_s1.ready.poke(true.B)
      wait.expect(false.B)
      dut.io.dirRead_s1.valid.expect(true.B)
      dut.clock.step()
      dut.io.dirRead_s1.ready.poke(false.B)
      wait.expect(false.B)
    }
  }

  it should "dispatch an early refill snapshot while the directory is busy" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, observeReplayStalls = true)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(p.sets + 1)
      dut.io.dirRead_s1.ready.poke(false.B)
      dut.io.mshrTask.bits.mshrTask.poke(true.B)
      dut.io.mshrTask.bits.refill.poke(true.B)
      dut.io.mshrTask.bits.earlyRefill.poke(true.B)
      dut.io.mshrTask.bits.useMetaSnapshot.poke(true.B)
      dut.io.mshrTask.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrTask.bits.mshrId.poke(1.U)
      dut.io.mshrTask.valid.poke(true.B)
      dut.io.mshrTask.ready.expect(true.B)
      dut.clock.step()
      dut.io.mshrTask.valid.poke(false.B)
      dut.io.snapshotReplayDirectoryWait.get.expect(false.B)
      dut.io.dirRead_s1.valid.expect(false.B)
      dut.io.taskInfo_s1.valid.expect(true.B)
      dut.clock.step()
      dut.io.refillBufRead_s2.valid.expect(true.B)
      dut.io.refillBufRead_s2.bits.id.expect(1.U)
      dut.clock.step()
      dut.io.taskToPipe_s2.valid.expect(true.B)
      dut.io.taskToPipe_s2.bits.earlyRefill.expect(true.B)
    }
  }

  for (reserved <- Seq(true, false)) {
    it should s"bypass a busy directory for ordinary refill only with a reserved way (reserved=$reserved)" in {
      val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, observeReplayStalls = true)
      test(new RequestArb(p)) { dut =>
        init(dut, p)
        dut.clock.step(p.sets + 1)
        dut.io.dirRead_s1.ready.poke(false.B)
        val task = dut.io.mshrTask.bits
        task.mshrTask.poke(true.B)
        task.refill.poke(true.B)
        task.useMetaSnapshot.poke(reserved.B)
        task.refillUseReservedWay.poke(reserved.B)
        task.replProbe.poke((!reserved).B)
        task.opcode.poke(InternalOpcode.ReadShared)
        dut.io.mshrTask.valid.poke(true.B)
        dut.io.mshrTask.ready.expect(true.B)
        dut.clock.step()
        dut.io.mshrTask.valid.poke(false.B)
        dut.io.dirRead_s1.valid.expect(false.B)
        dut.io.taskInfo_s1.valid.expect(reserved.B)
        if (!reserved) {
          dut.io.dirRead_s1.ready.poke(true.B)
          dut.io.dirRead_s1.valid.expect(true.B)
          dut.io.taskInfo_s1.valid.expect(true.B)
        }
      }
    }
  }

  it should "dispatch consecutive unblocked replays with only MCP2 spacing" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new RequestArb(p)) { dut =>
      init(dut, p)
      dut.clock.step(p.sets + 1)
      val in = dut.io.mshrTask
      in.bits.channel.poke(TaskChannel.Req)
      in.bits.opcode.poke(InternalOpcode.ReadShared)
      in.bits.mshrTask.poke(true.B)
      in.bits.refill.poke(true.B)
      in.bits.useMetaSnapshot.poke(true.B)
      in.bits.refillUseReservedWay.poke(true.B)
      in.bits.txTarget.poke((1 << TxTarget.CchiDat).U)

      var issued = 0
      val accepts = Vector.newBuilder[(Int, Int)]
      val s1 = Vector.newBuilder[(Int, Int)]
      val pipe = Vector.newBuilder[(Int, Int)]
      for (cycle <- 0 until 7) {
        in.valid.poke((issued < 2).B)
        if (issued < 2) {
          in.bits.mshrId.poke(issued.U)
          in.bits.set.poke(issued.U)
          if (in.ready.peek().litToBoolean) {
            accepts += ((in.bits.mshrId.peek().litValue.toInt, cycle))
            issued += 1
          }
        }
        for ((port, events) <- Seq(dut.io.taskInfo_s1 -> s1, dut.io.taskToPipe_s2 -> pipe)
             if port.valid.peek().litToBoolean) {
          events += ((port.bits.mshrId.peek().litValue.toInt, cycle))
        }
        dut.clock.step()
      }
      val accepted = accepts.result()
      val dispatched = s1.result()
      val delivered = pipe.result()
      info(s"replay (mshrId, cycle): accepted=$accepted, s1=$dispatched, mainPipe=$delivered")
      accepted.map(_._1) shouldBe Vector(0, 1)
      accepted.head._2 shouldBe 0
      Set(1, 2) should contain(accepted.last._2)
      dispatched shouldBe Vector((0, 1), (1, 3))
      delivered shouldBe Vector((0, 3), (1, 5))
    }
  }

  it should "accept an MSHR replay before a same-cycle ordinary request" in {
    val p = CacheParams(capacityBytes = 128, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2)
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

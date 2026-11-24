package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MainPipeSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def init(dut: MainPipe, p: CacheParams): Unit = {
    dut.io.taskFromArb_s2.valid.poke(false.B)
    dut.io.dirResp_s3.valid.poke(false.B)
    dut.io.replResp_s3.valid.poke(false.B)
    dut.io.mshrAllocPtr.poke(0.U)
    dut.io.sliceId.poke(0.U)
    dut.io.prefetchTrain.ready.poke(true.B)
    dut.io.prefetchResp.ready.poke(true.B)
    dut.io.writeBackAllocId.poke(p.mshrCount.U)
    dut.io.nestedwbDataValid.poke(false.B)
    dut.io.refillBufResp_s3.valid.poke(false.B)
    for (beat <- 0 until p.beatCount) {
      dut.io.refillBufResp_s3.bits.data(beat).poke(0.U)
    }
    dut.io.dsError_s5.poke(false.B)
    for (beat <- 0 until p.beatCount) {
      dut.io.dsRdata_s5.data(beat).poke(0.U)
    }
    dut.io.cchiTXRSPTask.ready.poke(true.B)
    dut.io.cchiTXDATTask.ready.poke(true.B)
    dut.io.chiTXREQTask.ready.poke(true.B)
    dut.io.chiTXRSPTask.ready.poke(true.B)
    dut.io.chiTXDATTask.ready.poke(true.B)
    dut.io.chiDCTTask.ready.poke(true.B)
  }

  private def drive(dut: MainPipe, opcode: UInt, hit: Boolean): Unit = {
    dut.io.taskFromArb_s2.valid.poke(true.B)
    dut.io.taskFromArb_s2.bits.opcode.poke(opcode)
    dut.io.taskFromArb_s2.bits.set.poke(1.U)
    dut.io.taskFromArb_s2.bits.mshrTask.poke(false.B)
    dut.io.dirResp_s3.valid.poke(true.B)
    dut.io.dirResp_s3.bits.hit.poke(hit.B)
    dut.io.dirResp_s3.bits.set.poke(1.U)
    dut.io.dirResp_s3.bits.way.poke(1.U)
    dut.io.dirResp_s3.bits.error.poke(false.B)
  }

  it should "train exactly once at the s3 demand boundary with the original address and source" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadUnique, hit = false)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.tag.poke(9.U)
      dut.io.taskFromArb_s2.bits.srcID.poke(7.U)
      dut.io.taskFromArb_s2.bits.upstreamTraceTag.poke(true.B)
      dut.io.sliceId.poke(2.U)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.prefetchTrain.valid.expect(true.B)
      dut.io.prefetchTrain.bits.address.expect(((BigInt(9) << 10) | (1 << 8) | (2 << 6)).U)
      dut.io.prefetchTrain.bits.unique.expect(true.B)
      dut.io.prefetchTrain.bits.source.expect(7.U)
      dut.io.prefetchTrain.bits.traceTag.expect(true.B)
      dut.clock.step()
      dut.io.prefetchTrain.valid.expect(false.B)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.dirResp_s3.bits.meta.prefetch.poke(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.prefetchTrain.valid.expect(false.B)
    }
  }

  it should "train unique demand on a MakeUnique miss or prefetched hit" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      val task = dut.io.taskFromArb_s2.bits
      val dir = dut.io.dirResp_s3.bits
      task.channel.poke(TaskChannel.Req)
      task.tag.poke(9.U)
      task.srcID.poke(7.U)
      task.vaddr.poke(0x12340.U)
      task.vaddrValid.poke(true.B)
      dut.io.sliceId.poke(2.U)
      dir.meta.state.poke(CacheState.UC)
      dir.meta.prefetchSrc.poke(prefetch.PrefetchSource.PBOP.U)

      def submit(hit: Boolean, prefetched: Boolean, replay: Boolean = false, denied: Boolean = false): Unit = {
        drive(dut, InternalOpcode.MakeUnique, hit)
        dir.meta.prefetch.poke(prefetched.B)
        task.mshrTask.poke(replay.B)
        task.denied.poke(denied.B)
        dut.clock.step()
        dut.io.taskFromArb_s2.valid.poke(false.B)
        dut.io.dirResp_s3.valid.poke(false.B)
      }

      for (hit <- Seq(false, true)) {
        submit(hit, prefetched = hit)
        val train = dut.io.prefetchTrain
        train.valid.expect(true.B)
        train.bits.address.expect(((BigInt(9) << 10) | (1 << 8) | (2 << 6)).U)
        train.bits.vaddr.expect(0x12340.U)
        train.bits.vaddrValid.expect(true.B)
        train.bits.source.expect(7.U)
        train.bits.requestSource.expect(InternalOpcode.MakeUnique)
        train.bits.demand.expect(true.B)
        train.bits.unique.expect(true.B)
        train.bits.hit.expect(hit.B)
        train.bits.prefetched.expect(hit.B)
        dut.clock.step()
        train.valid.expect(false.B)
      }

      submit(hit = true, prefetched = false)
      dut.io.prefetchTrain.valid.expect(false.B)
      submit(hit = true, prefetched = true, replay = true)
      dut.io.prefetchTrain.valid.expect(false.B)
      submit(hit = false, prefetched = false, denied = true)
      dut.io.prefetchTrain.valid.expect(false.B)
    }
  }

  it should "train a merged demand once while ignoring ordinary replays" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.prefetchMergedDemand.poke(true.B)
      dut.io.taskFromArb_s2.bits.prefetchSource.poke(prefetch.PrefetchSource.PBOP.U)
      dut.io.dirResp_s3.bits.meta.prefetch.poke(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.prefetchTrain.valid.expect(true.B)
      dut.io.prefetchTrain.bits.hit.expect(true.B)
      dut.io.prefetchTrain.bits.prefetched.expect(true.B)
      dut.io.prefetchTrain.bits.prefetchSource.expect(prefetch.PrefetchSource.PBOP.U)
      dut.clock.step()
      dut.io.prefetchTrain.valid.expect(false.B)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.prefetchMergedDemand.poke(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.prefetchTrain.valid.expect(false.B)
    }
  }

  it should "snapshot merged training when refill retry cancels installation" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      val task = dut.io.taskFromArb_s2.bits
      dut.io.taskFromArb_s2.valid.poke(true.B)
      task.channel.poke(TaskChannel.Req)
      task.opcode.poke(InternalOpcode.ReadShared)
      task.mshrTask.poke(true.B)
      task.refill.poke(true.B)
      task.prefetchMergedDemand.poke(true.B)
      task.tag.poke(9.U)
      task.set.poke(1.U)
      task.srcID.poke(7.U)
      task.upstreamTraceTag.poke(true.B)
      task.prefetchSource.poke(prefetch.PrefetchSource.PBOP.U)
      task.useMetaSnapshot.poke(true.B)
      task.dirHit.poke(false.B)
      task.meta.tagErr.poke(false.B)
      dut.io.sliceId.poke(2.U)
      dut.io.dirResp_s3.bits.error.poke(false.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.retry.poke(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.tagWReq.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.prefetchTrain.valid.expect(true.B)
      dut.io.prefetchTrain.bits.address.expect(((BigInt(9) << 10) | (1 << 8) | (2 << 6)).U)
      dut.io.prefetchTrain.bits.source.expect(7.U)
      dut.io.prefetchTrain.bits.traceTag.expect(true.B)
      dut.io.prefetchTrain.bits.prefetched.expect(true.B)
      dut.clock.step()
      dut.io.prefetchTrain.valid.expect(false.B)
      // MSHRCtl clears the merge token after dispatch; retry must not require it again.
      dut.io.taskFromArb_s2.valid.poke(true.B)
      task.prefetchMergedDemand.poke(false.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.retry.poke(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.prefetchTrain.valid.expect(false.B)
    }
  }

  it should "retain local Stash terminal feedback and arbitrate competing completions" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.prefetchResp.ready.poke(false.B)
      // An older MSHR completion is held in s4 by its response sink.
      drive(dut, InternalOpcode.MakeUnique, hit = true)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.mshrId.poke(2.U)
      dut.io.cchiTXRSPTask.ready.poke(false.B)
      dut.clock.step()
      drive(dut, InternalOpcode.StashShared, hit = true)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.fromL2pft.poke(true.B)
      dut.io.taskFromArb_s2.bits.pftResp.poke(true.B)
      dut.io.taskFromArb_s2.bits.prefetchAddress.poke(0x1040.U)
      dut.io.taskFromArb_s2.bits.prefetchSource.poke(prefetch.PrefetchSource.PBOP.U)
      dut.io.taskFromArb_s2.bits.prefetchTraceTag.poke(true.B)
      dut.io.cchiTXRSPTask.ready.poke(true.B)
      dut.io.mshrDone.valid.expect(true.B)
      dut.io.mshrDone.bits.expect(2.U)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.prefetchResp.valid.expect(true.B)
      for (_ <- 0 until 4) {
        dut.io.prefetchResp.bits.address.expect(0x1040.U)
        dut.io.prefetchResp.bits.prefetchSource.expect(prefetch.PrefetchSource.PBOP.U)
        dut.io.prefetchResp.bits.traceTag.expect(true.B)
        dut.io.mshrDone.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.prefetchResp.ready.poke(true.B)
      dut.clock.step()
      dut.io.prefetchResp.valid.expect(false.B)
    }
  }

  it should "report denied Stash once without installing data or metadata" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.StashShared, hit = false)
      val task = dut.io.taskFromArb_s2.bits
      task.channel.poke(TaskChannel.Req)
      task.mshrTask.poke(true.B)
      task.denied.poke(true.B)
      task.fromL2pft.poke(true.B)
      task.pftResp.poke(true.B)
      task.prefetchSource.poke(prefetch.PrefetchSource.PBOP.U)
      task.prefetchAddress.poke(0x1080.U)
      task.prefetchTraceTag.poke(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.tagWReq.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.prefetchResp.valid.expect(true.B)
      dut.io.prefetchResp.bits.address.expect(0x1080.U)
      dut.io.prefetchResp.bits.denied.expect(true.B)
      dut.io.prefetchResp.bits.traceTag.expect(true.B)
      dut.clock.step()
      dut.io.prefetchResp.valid.expect(false.B)
    }
  }

  it should "retain dirty responsibility when a local ReadShared gets a clean copy" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.UD)
      dut.io.metaWReq.bits.meta.clientState.expect(1.U)
    }
  }

  it should "allocate a MakeUnique tag without accessing old target data" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.MakeUnique)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.tag.poke(123.U)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.way.poke(1.U)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.I)
      dut.io.tagWReq.valid.expect(true.B)
      dut.io.tagWReq.bits.tag.expect(123.U)
      dut.io.tagWReq.bits.way.expect(1.U)
      dut.io.metaWReq.bits.meta.client.expect(true.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.dsReq_s3.valid.expect(false.B)
    }
  }

  it should "install a dirty hit upgrade from granted data" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.dirHit.poke(true.B)
      dut.io.taskFromArb_s2.bits.refillDirty.poke(true.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.way.poke(1.U)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.SC)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.refillBufResp_s3.bits.data(0).poke(123.U)
      dut.io.dsReq_s3.bits.wen.expect(true.B)
      dut.io.dsWdata_s3.data(0).expect(123.U)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.UD)
      dut.io.cchiTXDATTask.bits.data.data(0).expect(123.U)
    }
  }

  it should "retain captured victim data when an older response stalls s5" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.cchiTXRSPTask.ready.poke(false.B)
      drive(dut, InternalOpcode.Evict, hit = false)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.mshrId.poke(3.U)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.replResp_s3.bits.meta.client.poke(false.B)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.refillBufResp_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.dsRdata_s5.data(0).poke(123.U)
      dut.io.dsRdata_s5.data(1).poke(456.U)
      dut.clock.step()
      dut.io.dsRdata_s5.data(0).poke(999.U)
      dut.io.dsRdata_s5.data(1).poke(999.U)
      dut.clock.step(3)
      dut.io.cchiTXRSPTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.victimWrite.valid.expect(true.B)
      dut.io.victimWrite.bits.id.expect(3.U)
      dut.io.victimWrite.bits.data.data(0).expect(123.U)
      dut.io.victimWrite.bits.data.data(1).expect(456.U)
    }
  }

  it should "retain the first victim request through the reserved downstream queue entrance" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.chiTXREQTask.ready.poke(false.B)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.sendVictimReq.poke(true.B)
      dut.io.taskFromArb_s2.bits.chiOpcode.poke(DownstreamOpcode.WriteBackFull)
      dut.io.taskFromArb_s2.bits.txnID.poke(3.U)
      dut.io.taskFromArb_s2.bits.memAttr.poke(13.U)
      dut.io.taskFromArb_s2.bits.txTarget.poke((1 << TxTarget.ChiReq).U)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
      dut.io.statusVecToTX(0).bits.needsCompAck.expect(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      for (_ <- 0 until 6) {
        dut.io.chiTXREQTask.valid.expect(true.B)
        dut.io.chiTXREQTask.bits.txnID.expect(3.U)
        dut.io.chiTXREQTask.bits.memAttr.expect(13.U)
        dut.clock.step()
      }
      dut.io.chiTXREQTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.chiTXREQTask.valid.expect(false.B)
    }
  }

  it should "preserve the existing client alias on a ReadOnce probe replay" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadOnce, hit = true)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.alias.poke(0.U)
      dut.io.dirResp_s3.bits.meta.alias.poke(1.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.SC)
      dut.io.dirResp_s3.bits.meta.client.poke(true.B)
      dut.io.metaWReq.valid.expect(true.B)
      dut.io.metaWReq.bits.meta.alias.expect(1.U)
    }
  }

  it should "source refill data error only from the new refill transaction" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.dirHit.poke(true.B)
      dut.io.taskFromArb_s2.bits.useMetaSnapshot.poke(true.B)
      dut.io.taskFromArb_s2.bits.meta.state.poke(CacheState.SC.litValue.U)
      dut.io.taskFromArb_s2.bits.meta.dataErr.poke(true.B)
      dut.io.taskFromArb_s2.bits.corrupt.poke(false.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.way.poke(1.U)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.I)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.refillBufResp_s3.bits.data(0).poke("h1111".U)
      dut.io.refillBufResp_s3.bits.data(1).poke("h2222".U)

      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.task.corrupt.expect(false.B)
      dut.io.metaWReq.valid.expect(true.B)
      dut.io.metaWReq.bits.meta.dataErr.expect(false.B)
    }
  }

  it should "replace an old cached error when probe replay uses fresh WBB data" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.useMetaSnapshot.poke(true.B)
      dut.io.taskFromArb_s2.bits.dirHit.poke(true.B)
      dut.io.taskFromArb_s2.bits.replaceData.poke(true.B)
      dut.io.taskFromArb_s2.bits.meta.state.poke(CacheState.SC.litValue.U)
      dut.io.taskFromArb_s2.bits.meta.dataErr.poke(true.B)
      dut.io.taskFromArb_s2.bits.corrupt.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(true.B)
      dut.io.writeBackBufResp_s3.bits.data(0).poke("h3333".U)
      dut.io.writeBackBufResp_s3.bits.data(1).poke("h4444".U)

      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.task.corrupt.expect(false.B)
      dut.io.cchiTXDATTask.bits.data.data(0).expect("h3333".U)
      dut.io.metaWReq.valid.expect(true.B)
      dut.io.metaWReq.bits.meta.dataErr.expect(false.B)
    }
  }

  it should "commit dirty client metadata on Once and Query probe replays" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      for (opcode <- Seq(DownstreamSnoopOpcode.SnpOnce, DownstreamSnoopOpcode.SnpQuery)) {
        dut.io.taskFromArb_s2.valid.poke(true.B)
        dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Snp)
        dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.Snoop)
        dut.io.taskFromArb_s2.bits.chiOpcode.poke(opcode)
        dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
        dut.io.taskFromArb_s2.bits.useMetaSnapshot.poke(true.B)
        dut.io.taskFromArb_s2.bits.dirHit.poke(true.B)
        dut.io.taskFromArb_s2.bits.meta.state.poke(CacheState.UD.litValue.U)
        dut.io.taskFromArb_s2.bits.meta.client.poke(true.B)
        dut.io.taskFromArb_s2.bits.meta.clientState.poke(2.U)
        dut.io.taskFromArb_s2.bits.retToSrc.poke(false.B)
        dut.io.taskFromArb_s2.bits.snpHitVictim.poke(false.B)
        dut.io.metaWReq.valid.expect(true.B)
        dut.io.metaWReq.bits.meta.state.expect(CacheState.UD)
        dut.io.metaWReq.bits.meta.client.expect(true.B)
        dut.io.metaWReq.bits.meta.clientState.expect(2.U)
      }
    }
  }

  it should "drop NDERR writeback data while completing the reservation drain" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.WriteBackFull)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.drainWriteBack.poke(true.B)
      dut.io.taskFromArb_s2.bits.writeBackId.poke(16.U)
      dut.io.taskFromArb_s2.bits.denied.poke(true.B)
      dut.io.writeBackBufResp_s3.valid.poke(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.tagWReq.valid.expect(false.B)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.I)
      dut.io.writeBackDrainDone.valid.expect(true.B)
      dut.io.writeBackDrainDone.bits.expect(16.U)
    }
  }

  it should "route internal Flush for every coherence state without external completions" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      for (state <- Seq(CacheState.I, CacheState.SC, CacheState.UC, CacheState.UD)) {
        drive(dut, InternalOpcode.CleanInvalid, hit = state != CacheState.I)
        dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
        dut.io.taskFromArb_s2.bits.cmoAll.poke(true.B)
        dut.io.taskFromArb_s2.bits.mshrTask.poke(false.B)
        dut.io.dirResp_s3.bits.meta.state.poke(state)
        dut.io.dirResp_s3.bits.meta.client.poke(false.B)
        dut.io.mshrAlloc_s3.valid.expect((state != CacheState.I).B)
        dut.io.cchiTXRSPTask.valid.expect(false.B)
        dut.io.cmoLineDone.expect((state == CacheState.I).B)
        dut.io.dsReq_s3.valid.expect((state == CacheState.UD).B)
        dut.clock.step()
        dut.io.taskFromArb_s2.valid.poke(false.B)
        dut.io.dirResp_s3.valid.poke(false.B)
        dut.clock.step(4)
        if (state != CacheState.I) {
          dut.io.taskFromArb_s2.valid.poke(true.B)
          dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
          dut.io.taskFromArb_s2.bits.useMetaSnapshot.poke(true.B)
          dut.io.taskFromArb_s2.bits.dirHit.poke(true.B)
          dut.io.taskFromArb_s2.bits.meta.state.poke(state.litValue.U)
          dut.io.cchiTXRSPTask.valid.expect(false.B)
          dut.io.cmoLineDone.expect(true.B)
          dut.io.metaWReq.bits.meta.state.expect(CacheState.I)
          dut.io.mshrDone.valid.expect(true.B)
          dut.clock.step()
          dut.io.taskFromArb_s2.valid.poke(false.B)
          dut.io.taskFromArb_s2.bits.useMetaSnapshot.poke(false.B)
          dut.clock.step(3)
        }
      }
    }
  }

  it should "retain every completion when s3 s4 and s5 claim the single port together" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 4)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.cchiTXRSPTask.ready.poke(false.B)
      dut.io.cchiTXDATTask.ready.poke(false.B)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      val task = dut.io.taskFromArb_s2.bits
      task.channel.poke(TaskChannel.Req)
      task.opcode.poke(InternalOpcode.CleanInvalid)
      task.mshrTask.poke(true.B)
      task.mshrId.poke(0.U)
      task.useMetaSnapshot.poke(true.B)
      task.dirHit.poke(false.B)
      dut.clock.step() // CMO completion retained in s4
      task.opcode.poke(InternalOpcode.ReadShared)
      task.mshrId.poke(1.U)
      task.refill.poke(true.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.I)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.clock.step() // CMO in s5, data response in s4
      task.channel.poke(TaskChannel.Snp)
      task.opcode.poke(InternalOpcode.Snoop)
      task.chiOpcode.poke(DownstreamSnoopOpcode.SnpShared)
      task.mshrId.poke(2.U)
      task.refill.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.refillBufResp_s3.valid.poke(false.B)
      dut.io.cchiTXRSPTask.ready.poke(true.B)
      dut.io.cchiTXDATTask.ready.poke(true.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.chiTXRSPTask.valid.expect(true.B)
      dut.io.mshrDone.valid.expect(true.B)
      dut.io.mshrDone.bits.expect(0.U)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      for (id <- Seq(1, 2)) {
        dut.io.cchiTXRSPTask.valid.expect(false.B)
        dut.io.cchiTXDATTask.valid.expect(false.B)
        dut.io.chiTXRSPTask.valid.expect(false.B)
        dut.io.mshrDone.valid.expect(true.B)
        dut.io.mshrDone.bits.expect(id.U)
        dut.clock.step()
      }
      dut.io.mshrDone.valid.expect(false.B)
      dut.clock.step(3)
      dut.io.mshrDone.valid.expect(false.B)
    }
  }

  it should "retire an s4 completion without waiting for an unrelated stalled s5 response" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 4)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.cchiTXDATTask.ready.poke(false.B)
      drive(dut, InternalOpcode.ReadOnce, hit = true)
      dut.clock.step()
      val task = dut.io.taskFromArb_s2.bits
      task.opcode.poke(InternalOpcode.CleanInvalid)
      task.mshrTask.poke(true.B)
      task.useMetaSnapshot.poke(true.B)
      task.dirHit.poke(false.B)
      task.mshrId.poke(0.U)
      dut.io.cchiTXRSPTask.ready.poke(false.B)
      dut.clock.step() // old DAT stalled in s5; CMO completion held in s4
      task.mshrId.poke(1.U)
      dut.io.cchiTXRSPTask.ready.poke(true.B)
      dut.io.mshrDone.valid.expect(true.B)
      dut.io.mshrDone.bits.expect(0.U)
      dut.clock.step() // retired s4 accepts the new held CMO
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.mshrDone.valid.expect(true.B)
      dut.io.mshrDone.bits.expect(1.U)
      dut.clock.step()
      dut.io.mshrDone.valid.expect(false.B)
      dut.io.cchiTXDATTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.cchiTXDATTask.valid.expect(false.B)
    }
  }

  it should "allocate an MSHR for a miss" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = false)
      dut.io.mshrAlloc_s3.valid.expect(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(false.B)
    }
  }

  it should "start a DataStorage read for a local read hit" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.SC)
      dut.io.metaWReq.bits.meta.client.expect(true.B)
    }
  }

  it should "probe L1D before serving a read when the client owns the line" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.taskFromArb_s2.bits.srcID.poke(2.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.dirResp_s3.bits.meta.client.poke(true.B)
      dut.io.dirResp_s3.bits.meta.clientID.poke(3.U)
      dut.io.mshrAlloc_s3.valid.expect(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
    }
  }

  it should "serve a same-client ReadUnique from DataStorage without a snoop" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadUnique, hit = true)
      dut.io.taskFromArb_s2.bits.srcID.poke(2.U)
      dut.io.taskFromArb_s2.bits.alias.poke(1.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UC)
      dut.io.dirResp_s3.bits.meta.client.poke(true.B)
      dut.io.dirResp_s3.bits.meta.clientID.poke(2.U)
      dut.io.dirResp_s3.bits.meta.alias.poke(1.U)
      dut.io.mshrAlloc_s3.valid.expect(false.B)
      dut.io.dsReq_s3.valid.expect(true.B)
      dut.io.dsReq_s3.bits.wen.expect(false.B)
    }
  }

  it should "honor ExpCompData only while the requester retains its data" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, aliasBits = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      // Check the local path and the post-upgrade replay against the same contract.
      for (replay <- Seq(false, true); exp <- Seq(false, true);
           retained <- Seq(false, true)) {
        drive(dut, InternalOpcode.ReadUnique, hit = true)
        val t = dut.io.taskFromArb_s2.bits
        t.channel.poke(TaskChannel.Req)
        t.srcID.poke(3.U)
        t.alias.poke(2.U)
        t.expCompData.poke(exp.B)
        t.mshrTask.poke(replay.B)
        val m = dut.io.dirResp_s3.bits.meta
        m.state.poke(CacheState.UC)
        m.client.poke(retained.B)
        m.clientState.poke((if (retained) 1 else 0).U)
        m.clientID.poke(3.U)
        m.alias.poke(2.U)
        dut.io.cchiTXRSPTask.valid.expect((retained && !exp).B)
        dut.io.cchiTXDATTask.valid.expect(false.B)
        dut.io.dsReq_s3.valid.expect((!retained || exp).B)
        if (retained && !exp) {
          dut.io.cchiTXRSPTask.bits.resp.expect(2.U)
          dut.io.statusVecToTX(0).bits.needsCompAck.expect(true.B)
        }
        dut.clock.step()
        dut.io.taskFromArb_s2.valid.poke(false.B)
        dut.io.dirResp_s3.valid.poke(false.B)
        dut.clock.step()
        dut.io.cchiTXDATTask.valid.expect((!retained || exp).B)
        dut.clock.step(4)
      }
      // A different alias must invalidate the old copy, even with ExpCompData=0.
      drive(dut, InternalOpcode.ReadUnique, hit = true)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(false.B)
      dut.io.taskFromArb_s2.bits.expCompData.poke(false.B)
      dut.io.dirResp_s3.bits.meta.client.poke(true.B)
      dut.io.dirResp_s3.bits.meta.clientState.poke(1.U)
      dut.io.dirResp_s3.bits.meta.alias.poke(1.U)
      dut.io.mshrAlloc_s3.valid.expect(true.B)
      dut.io.cchiTXRSPTask.valid.expect(false.B)
    }
  }

  it should "choose Comp or CompData again from the current refill ownership snapshot" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      for (retained <- Seq(true, false); exp <- Seq(false, true)) {
        drive(dut, InternalOpcode.ReadUnique, hit = true)
        val t = dut.io.taskFromArb_s2.bits
        t.channel.poke(TaskChannel.Req)
        t.srcID.poke(3.U)
        t.expCompData.poke(exp.B)
        t.mshrTask.poke(true.B)
        t.refill.poke(true.B)
        t.useMetaSnapshot.poke(true.B)
        t.dirHit.poke(true.B)
        t.meta.state.poke(CacheState.SC.litValue.U)
        t.meta.client.poke(retained.B)
        t.meta.clientState.poke((if (retained) 1 else 0).U)
        t.meta.clientID.poke(3.U)
        dut.io.replResp_s3.valid.poke(true.B)
        dut.io.replResp_s3.bits.retry.poke(false.B)
        dut.io.refillBufResp_s3.valid.poke(true.B)
        val permissionOnly = retained && !exp
        dut.io.cchiTXRSPTask.valid.expect(permissionOnly.B)
        dut.io.cchiTXDATTask.valid.expect((!permissionOnly).B)
        dut.io.dsReq_s3.valid.expect((!permissionOnly).B)
        dut.io.tagWReq.valid.expect((!permissionOnly).B)
        dut.io.metaWReq.valid.expect(true.B)
        dut.io.metaWReq.bits.meta.state.expect(CacheState.UC)
        dut.io.mshrDone.valid.expect(true.B)
        dut.clock.step()
        dut.io.taskFromArb_s2.valid.poke(false.B)
        dut.io.dirResp_s3.valid.poke(false.B)
        dut.io.replResp_s3.valid.poke(false.B)
        dut.clock.step(4)
      }
    }
  }

  it should "treat every alias as equal when TagAlias_Width is zero" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, aliasBits = 0)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.taskFromArb_s2.bits.srcID.poke(2.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.SC)
      dut.io.dirResp_s3.bits.meta.client.poke(true.B)
      dut.io.dirResp_s3.bits.meta.clientID.poke(2.U)
      dut.io.mshrAlloc_s3.valid.expect(false.B)
      dut.io.dsReq_s3.valid.expect(true.B)
    }
  }

  it should "return DataStorage data after the s5 delay" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.dsRdata_s5.data(0).poke("h1111".U)
      dut.io.dsRdata_s5.data(1).poke("h2222".U)
      drive(dut, InternalOpcode.ReadOnce, hit = true)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.data.data(0).expect("h1111".U)
      dut.io.cchiTXDATTask.bits.data.data(1).expect("h2222".U)
    }
  }

  it should "install refill data and emit the replayed CompData" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.way.poke(1.U)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.refillBufResp_s3.bits.data(0).poke("h1111".U)
      dut.io.refillBufResp_s3.bits.data(1).poke("h2222".U)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.dsReq_s3.valid.expect(true.B)
      dut.io.dsReq_s3.bits.wen.expect(true.B)
      dut.io.dsWdata_s3.data(0).expect("h1111".U)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.data.data(1).expect("h2222".U)
    }
  }

  it should "propagate NDERR without installing refill data" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.denied.poke(true.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.I)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.tagWReq.valid.expect(false.B)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.task.denied.expect(true.B)
      dut.io.mshrDone.valid.expect(true.B)
    }
  }

  it should "complete Stash refill without returning CompData" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.expCompStash.poke(true.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.I)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.cchiTXRSPTask.bits.opcode.expect(InternalOpcode.StashShared)
      dut.io.dsReq_s3.valid.expect(true.B)
      dut.io.mshrDone.valid.expect(true.B)
    }
  }

  it should "complete MakeUnique replay with Comp and no data" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.MakeUnique)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(false.B)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.way.poke(1.U)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(true.B)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.UC)
      dut.io.mshrDone.valid.expect(true.B)
    }
  }

  it should "block refill installation while a clean victim is unreleased" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.victimComplete.poke(false.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.SC)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.dsReq_s3.valid.expect(true.B) // WriteEvictOrEvict may request clean data
      dut.io.dsReq_s3.bits.wen.expect(false.B)
      // Once the Victim bytes were copied to the WBB, the same blocked
      // refill must neither overwrite them with the older DataStorage line
      // nor install the incoming refill before the Victim finishes.
      dut.io.taskFromArb_s2.bits.replaceData.poke(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
    }
  }

  it should "send the early critical beat without installing while the victim is unreleased" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.earlyRefill.poke(true.B)
      dut.io.taskFromArb_s2.bits.partialData.poke(true.B)
      dut.io.taskFromArb_s2.bits.beatMask.poke(2.U)
      dut.io.taskFromArb_s2.bits.useMetaSnapshot.poke(true.B)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.way.poke(1.U)
      dut.io.taskFromArb_s2.bits.dirHit.poke(false.B)
      dut.io.taskFromArb_s2.bits.victimComplete.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.taskFromArb_s2.bits.meta.state.poke(CacheState.UD.litValue.U)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.refillBufResp_s3.bits.data(1).poke("h2222".U)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.task.beatMask.expect(2.U)
      dut.io.cchiTXDATTask.bits.data.data(1).expect("h2222".U)
      dut.io.dsReq_s3.valid.expect(false.B) // the victim way is not touched
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.tagWReq.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
    }
  }

  it should "install a reserved empty-way refill from its snapshot while the directory is busy" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      val task = dut.io.taskFromArb_s2.bits
      dut.io.taskFromArb_s2.valid.poke(true.B)
      task.opcode.poke(InternalOpcode.ReadShared)
      task.channel.poke(TaskChannel.Req)
      task.mshrTask.poke(true.B)
      task.refill.poke(true.B)
      task.useMetaSnapshot.poke(true.B)
      task.refillUseReservedWay.poke(true.B)
      task.meta.state.poke(CacheState.I.litValue.U)
      task.set.poke(1.U)
      task.way.poke(1.U)
      task.tag.poke(3.U)
      task.srcID.poke(2.U)
      task.alias.poke(1.U)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.refillBufResp_s3.bits.data(0).poke(0x1234.U)
      dut.io.refillBufResp_s3.bits.data(1).poke(0x5678.U)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.data.data(0).expect(0x1234.U)
      dut.io.cchiTXDATTask.bits.data.data(1).expect(0x5678.U)
      dut.io.dsReq_s3.valid.expect(true.B)
      dut.io.dsReq_s3.bits.wen.expect(true.B)
      dut.io.dsReq_s3.bits.way.expect(1.U)
      dut.io.metaWReq.valid.expect(true.B)
      dut.io.metaWReq.bits.way.expect(1.U)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.SC)
      dut.io.metaWReq.bits.meta.clientID.expect(2.U)
      dut.io.metaWReq.bits.meta.alias.expect(1.U)
      dut.io.tagWReq.valid.expect(true.B)
      dut.io.tagWReq.bits.way.expect(1.U)
      dut.io.mshrDone.valid.expect(true.B)
    }
  }

  it should "defer PBOP feedback until refill can finish after victim release" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      val task = dut.io.taskFromArb_s2.bits
      dut.io.taskFromArb_s2.valid.poke(true.B)
      task.opcode.poke(InternalOpcode.StashShared)
      task.mshrTask.poke(true.B)
      task.mshrId.poke(1.U)
      task.fromL2pft.poke(true.B)
      task.refill.poke(true.B)
      task.victimComplete.poke(false.B)
      task.pftResp.poke(true.B)
      task.prefetchAddress.poke(0x1040.U)
      task.prefetchSource.poke(prefetch.PrefetchSource.PBOP.U)
      task.prefetchTraceTag.poke(true.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.SC)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.mshrDone.valid.expect(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      for (_ <- 0 until 5) {
        dut.io.prefetchResp.valid.expect(false.B)
        dut.io.mshrDone.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.taskFromArb_s2.valid.poke(true.B)
      task.victimComplete.poke(true.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.mshrDone.valid.expect(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.prefetchResp.valid.expect(true.B)
      dut.io.prefetchResp.bits.address.expect(0x1040.U)
      dut.io.prefetchResp.bits.prefetchSource.expect(prefetch.PrefetchSource.PBOP.U)
      dut.io.prefetchResp.bits.traceTag.expect(true.B)
      dut.clock.step()
      dut.io.prefetchResp.valid.expect(false.B)
      dut.clock.step(3)
      dut.io.prefetchResp.valid.expect(false.B)
    }
  }

  it should "capture a dirty victim into WriteBackBuffer" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.mshrId.poke(1.U)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.way.poke(1.U)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.dsReq_s3.valid.expect(true.B)
      dut.io.dsReq_s3.bits.wen.expect(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.refillBufResp_s3.valid.poke(false.B)
      dut.io.dsRdata_s5.data(0).poke("h1111".U)
      dut.io.dsRdata_s5.data(1).poke("h2222".U)
      dut.clock.step()
      dut.io.victimWrite.valid.expect(true.B)
      dut.io.victimWrite.bits.id.expect(1.U)
      dut.io.victimWrite.bits.data.data(1).expect("h2222".U)
      dut.io.victimDataReady.valid.expect(true.B)
    }
  }

  it should "allocate a probe MSHR when a downstream Snoop sees an L1D client" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Snp)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.Snoop)
      dut.io.taskFromArb_s2.bits.chiOpcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.taskFromArb_s2.bits.srcID.poke(4.U)
      dut.io.taskFromArb_s2.bits.txnID.poke(6.U)
      dut.io.dirResp_s3.valid.poke(true.B)
      dut.io.dirResp_s3.bits.hit.poke(true.B)
      dut.io.dirResp_s3.bits.way.poke(1.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.SC)
      dut.io.dirResp_s3.bits.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.valid.expect(true.B)
      dut.io.chiTXRSPTask.valid.expect(false.B)
    }
  }

  it should "emit Home and DCT data for a forwarded Snoop" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Snp)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.Snoop)
      dut.io.taskFromArb_s2.bits.chiOpcode.poke(DownstreamSnoopOpcode.SnpSharedFwd)
      dut.io.taskFromArb_s2.bits.srcID.poke(4.U)
      dut.io.taskFromArb_s2.bits.txnID.poke(6.U)
      dut.io.taskFromArb_s2.bits.fwdNID.poke(9.U)
      dut.io.taskFromArb_s2.bits.fwdTxnID.poke(10.U)
      dut.io.taskFromArb_s2.bits.txTarget.poke(
        ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat) | (1 << TxTarget.Dct)).U)
      dut.io.dirResp_s3.valid.poke(true.B)
      dut.io.dirResp_s3.bits.hit.poke(true.B)
      dut.io.dirResp_s3.bits.way.poke(1.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.dirResp_s3.bits.meta.client.poke(false.B)
      dut.io.dsRdata_s5.data(0).poke("h1111".U)
      dut.io.dsRdata_s5.data(1).poke("h2222".U)
      dut.io.mshrAlloc_s3.valid.expect(true.B) // CPL2 allocates DCT context even without an L1 client
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.clock.step()
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.useMetaSnapshot.poke(true.B)
      dut.io.taskFromArb_s2.bits.dirHit.poke(true.B)
      dut.io.taskFromArb_s2.bits.meta.state.poke(3.U)
      dut.io.taskFromArb_s2.bits.meta.client.poke(false.B)
      dut.io.mshrAlloc_s3.valid.expect(false.B)
      dut.io.dsReq_s3.valid.expect(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.clock.step()
      dut.io.chiTXDATTask.valid.expect(true.B)
      dut.io.chiTXDATTask.bits.task.chiOpcode.expect(DownstreamDataOpcode.SnpRespDataFwded)
      dut.io.chiDCTTask.valid.expect(true.B)
      dut.io.chiDCTTask.bits.task.chiOpcode.expect(DownstreamDataOpcode.CompData)
      dut.io.chiDCTTask.bits.task.tgtID.expect(9.U)
      dut.io.chiDCTTask.bits.task.txnID.expect(10.U)
      dut.io.chiDCTTask.bits.task.homeNID.expect(4.U)
      dut.io.chiDCTTask.bits.task.dbID.expect(6.U)
    }
  }

  it should "complete a replayed CMO and invalidate its directory entry" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.CleanInvalid)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.dirResp_s3.valid.poke(true.B)
      dut.io.dirResp_s3.bits.hit.poke(true.B)
      dut.io.dirResp_s3.bits.way.poke(1.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.cchiTXRSPTask.bits.opcode.expect(InternalOpcode.CleanInvalid)
      dut.io.metaWReq.valid.expect(true.B)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.I)
      dut.io.mshrDone.valid.expect(true.B)
      // CleanShared retains the original unique permission after cleaning,
      // as CPL2's compensating Meta write does.
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.CleanShared)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.cchiTXRSPTask.bits.opcode.expect(InternalOpcode.CleanShared)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.UC)
    }
  }

  it should "drain WriteBackFull data into DataStorage" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.WriteBackFull)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.drainWriteBack.poke(true.B)
      dut.io.taskFromArb_s2.bits.writeBackId.poke(3.U)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.way.poke(1.U)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(true.B)
      dut.io.writeBackBufResp_s3.bits.data(0).poke("h1111".U)
      dut.io.writeBackBufResp_s3.bits.data(1).poke("h2222".U)
      dut.io.dsReq_s3.valid.expect(true.B)
      dut.io.dsReq_s3.bits.wen.expect(true.B)
      dut.io.dsReq_s3.bits.way.expect(1.U)
      dut.io.dsWdata_s3.data(1).expect("h2222".U)
      dut.io.metaWReq.valid.expect(true.B)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.UD)
      dut.io.writeBackDrainDone.valid.expect(true.B)
      dut.io.writeBackDrainDone.bits.expect(3.U)
    }
  }

  it should "emit a local completion for Evict" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.Evict, hit = false)
      dut.io.mshrAlloc_s3.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.cchiTXRSPTask.bits.opcode.expect(InternalOpcode.Evict)
    }
  }

  it should "clear the Evict client while preserving resident metadata under response stalls" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.Evict, hit = true)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Evt)
      dut.io.taskFromArb_s2.bits.srcID.poke(2.U)
      val meta = dut.io.dirResp_s3.bits.meta
      meta.client.poke(true.B)
      meta.clientState.poke(2.U)
      meta.clientID.poke(2.U)
      meta.alias.poke(1.U)
      meta.prefetch.poke(true.B)
      meta.accessed.poke(true.B)
      meta.tagErr.poke(true.B)
      meta.dataErr.poke(true.B)
      dut.io.cchiTXRSPTask.ready.poke(false.B)
      for (state <- Seq(CacheState.SC, CacheState.UC, CacheState.UD)) {
        meta.state.poke(state)
        dut.io.metaWReq.valid.expect(true.B)
        dut.io.metaWReq.bits.set.expect(1.U)
        dut.io.metaWReq.bits.way.expect(1.U)
        dut.io.metaWReq.bits.meta.state.expect(state)
        dut.io.metaWReq.bits.meta.client.expect(false.B)
        dut.io.metaWReq.bits.meta.clientState.expect(0.U)
        dut.io.metaWReq.bits.meta.clientID.expect(2.U)
        dut.io.metaWReq.bits.meta.alias.expect(1.U)
        dut.io.metaWReq.bits.meta.prefetch.expect(true.B)
        dut.io.metaWReq.bits.meta.accessed.expect(true.B)
        dut.io.metaWReq.bits.meta.tagErr.expect(true.B)
        dut.io.metaWReq.bits.meta.dataErr.expect(true.B)
        dut.io.dsReq_s3.valid.expect(false.B)
        dut.io.tagWReq.valid.expect(false.B)
        dut.io.mshrAlloc_s3.valid.expect(false.B)
      }
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      for (_ <- 0 until 4) {
        dut.io.metaWReq.valid.expect(false.B)
        dut.io.cchiTXRSPTask.valid.expect(true.B)
        dut.io.cchiTXRSPTask.bits.opcode.expect(InternalOpcode.Evict)
        dut.clock.step()
      }
      dut.io.cchiTXRSPTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.cchiTXRSPTask.valid.expect(false.B)
    }
  }

  it should "avoid Evict metadata writes for misses and non-EVT or replay tasks" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.Evict, hit = false)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Evt)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.dirResp_s3.bits.hit.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Evt)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(false.B)
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.metaWReq.valid.expect(false.B)
    }
  }

  it should "keep dirty CMO copyback separate from CompCMO completion under stalls" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 4)
    for ((opcode, retainsData) <- Seq((InternalOpcode.CleanShared, true),
      (InternalOpcode.CleanInvalid, false))) {
      test(new MainPipe(p)) { dut =>
        init(dut, p)
        val task = dut.io.taskFromArb_s2.bits
        dut.io.taskFromArb_s2.valid.poke(true.B)
        task.opcode.poke(opcode)
        task.channel.poke(TaskChannel.Req)
        task.mshrTask.poke(true.B)
        task.sendVictimData.poke(true.B)
        task.replaceData.poke(true.B)
        task.useMetaSnapshot.poke(true.B)
        task.meta.state.poke(CacheState.UD.litValue.U)
        task.mshrId.poke(2.U)
        task.set.poke(1.U)
        task.way.poke(1.U)
        task.chiOpcode.poke(DownstreamDataOpcode.CopyBackWrData)
        task.tgtID.poke(7.U)
        task.txnID.poke(9.U)
        task.resp.poke(6.U)
        dut.io.dirResp_s3.valid.poke(false.B)
        dut.io.writeBackBufResp_s3.valid.poke(true.B)
        dut.io.writeBackBufResp_s3.bits.data(0).poke("h3333".U)
        dut.io.writeBackBufResp_s3.bits.data(1).poke("h4444".U)
        dut.io.chiTXDATTask.ready.poke(false.B)
        dut.io.chiTXDATTask.valid.expect(true.B)
        dut.io.chiTXDATTask.bits.task.resp.expect(6.U)
        dut.io.cchiTXRSPTask.valid.expect(false.B)
        dut.io.cchiTXDATTask.valid.expect(false.B)
        dut.io.metaWReq.valid.expect(false.B)
        dut.io.dsReq_s3.valid.expect(retainsData.B)
        if (retainsData) {
          dut.io.dsReq_s3.bits.wen.expect(true.B)
          dut.io.dsWdata_s3.data(1).expect("h4444".U)
        }
        dut.io.mshrDone.valid.expect(false.B)
        dut.io.victimDataDone.valid.expect(false.B)
        dut.clock.step()
        dut.io.taskFromArb_s2.valid.poke(false.B)
        dut.io.writeBackBufResp_s3.valid.poke(false.B)
        for (_ <- 0 until 4) {
          dut.io.chiTXDATTask.valid.expect(true.B)
          dut.io.chiTXDATTask.bits.task.chiOpcode.expect(DownstreamDataOpcode.CopyBackWrData)
          dut.io.chiTXDATTask.bits.task.txnID.expect(9.U)
          dut.io.chiTXDATTask.bits.task.resp.expect(6.U)
          dut.io.chiTXDATTask.bits.data.data(0).expect("h3333".U)
          dut.io.chiTXDATTask.bits.data.data(1).expect("h4444".U)
          dut.io.cchiTXRSPTask.valid.expect(false.B)
          dut.io.mshrDone.valid.expect(false.B)
          dut.io.victimDataDone.valid.expect(false.B)
          dut.clock.step()
        }
        dut.io.chiTXDATTask.ready.poke(true.B)
        dut.io.victimDataDone.valid.expect(true.B)
        dut.io.victimDataDone.bits.expect(2.U)
        dut.clock.step()
        dut.io.chiTXDATTask.valid.expect(false.B)
        dut.io.cchiTXRSPTask.valid.expect(false.B)
        dut.io.mshrDone.valid.expect(false.B)
      }
    }
  }

  it should "send only CopyBackWrData for a victim release replay" in {    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.sendVictimData.poke(true.B)
      dut.io.taskFromArb_s2.bits.replaceData.poke(true.B)
      dut.io.taskFromArb_s2.bits.mshrId.poke(2.U)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.way.poke(1.U)
      dut.io.taskFromArb_s2.bits.chiOpcode.poke(DownstreamDataOpcode.CopyBackWrData)
      dut.io.taskFromArb_s2.bits.tgtID.poke(7.U)
      dut.io.taskFromArb_s2.bits.txnID.poke(9.U)
      dut.io.taskFromArb_s2.bits.resp.poke(6.U)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(true.B)
      dut.io.writeBackBufResp_s3.bits.data(0).poke("h3333".U)
      dut.io.writeBackBufResp_s3.bits.data(1).poke("h4444".U)

      dut.io.chiTXDATTask.valid.expect(true.B)
      dut.io.chiTXDATTask.bits.task.chiOpcode.expect(DownstreamDataOpcode.CopyBackWrData)
      dut.io.chiTXDATTask.bits.task.tgtID.expect(7.U)
      dut.io.chiTXDATTask.bits.task.txnID.expect(9.U)
      dut.io.chiTXDATTask.bits.data.data(0).expect("h3333".U)
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(false.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
      dut.io.victimDataDone.valid.expect(true.B)
      dut.io.victimDataDone.bits.expect(2.U)
      dut.io.chiTXDATTask.ready.poke(true.B)
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.victimDataDone.valid.expect(false.B)
    }
  }

  it should "write Snoop-returned WriteBackBuffer data into DataStorage" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Snp)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.Snoop)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.replaceData.poke(true.B)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.way.poke(1.U)
      dut.io.taskFromArb_s2.bits.chiOpcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.taskFromArb_s2.bits.srcID.poke(4.U)
      dut.io.taskFromArb_s2.bits.txnID.poke(6.U)
      dut.io.dirResp_s3.valid.poke(true.B)
      dut.io.dirResp_s3.bits.hit.poke(true.B)
      dut.io.dirResp_s3.bits.way.poke(1.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.dirResp_s3.bits.meta.client.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(true.B)
      dut.io.writeBackBufResp_s3.bits.data(0).poke("h5555".U)
      dut.io.writeBackBufResp_s3.bits.data(1).poke("h6666".U)

      dut.io.dsReq_s3.valid.expect(true.B)
      dut.io.dsReq_s3.bits.wen.expect(true.B)
      dut.io.dsReq_s3.bits.set.expect(1.U)
      dut.io.dsReq_s3.bits.way.expect(1.U)
      dut.io.dsWdata_s3.data(0).expect("h5555".U)
      dut.io.dsWdata_s3.data(1).expect("h6666".U)
      dut.io.chiTXDATTask.valid.expect(true.B)
      dut.io.chiTXDATTask.bits.task.chiOpcode.expect(DownstreamDataOpcode.SnpRespData)
      dut.io.chiTXDATTask.bits.data.data(1).expect("h6666".U)

      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(false.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.dsReq_s3.bits.wen.expect(true.B)
      dut.io.dsReq_s3.bits.set.expect(1.U)
      dut.io.dsReq_s3.bits.way.expect(1.U)
      dut.io.dsWdata_s3.data(0).expect("h5555".U)
      dut.io.dsWdata_s3.data(1).expect("h6666".U)
    }
  }

  it should "copy Snoop pool data into its MSHR destination without another response" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.nestedwbDataValid.poke(true.B)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.copySnoopData.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.CleanInvalid)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.tag.poke("h55".U)
      dut.io.taskFromArb_s2.bits.writeBackId.poke(p.mshrCount.U)
      dut.io.writeBackBufResp_s3.valid.poke(true.B)
      dut.io.writeBackBufResp_s3.bits.data(0).poke("haaaa".U)
      dut.io.writeBackBufResp_s3.bits.data(1).poke("hbbbb".U)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(false.B)
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.chiTXDATTask.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
      dut.io.nestedwb.valid.expect(true.B)
      dut.io.nestedwb.bits.cSetDirty.expect(true.B)
      dut.io.nestedwb.bits.cRetainClient.expect(true.B)
      dut.io.nestedwb.bits.tag.expect("h55".U)
      dut.io.nestedwbData.data(0).expect("haaaa".U)
      dut.io.nestedwbData.data(1).expect("hbbbb".U)
      dut.io.snoopDataDone.valid.expect(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(false.B)
      dut.io.nestedwb.valid.expect(false.B)
      dut.io.snoopDataDone.valid.expect(false.B)
    }
  }

  it should "consume a victim snapshot for a nested Snoop without touching DataStorage" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Snp)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.Snoop)
      dut.io.taskFromArb_s2.bits.chiOpcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.taskFromArb_s2.bits.snpHitVictim.poke(true.B)
      dut.io.taskFromArb_s2.bits.snpHitVictimWithData.poke(true.B)
      dut.io.taskFromArb_s2.bits.snpHitVictimMeta.state.poke(3.U)
      dut.io.taskFromArb_s2.bits.snpHitVictimMeta.client.poke(false.B)
      dut.io.taskFromArb_s2.bits.snpHitVictimToClean.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(true.B)
      dut.io.writeBackBufResp_s3.bits.data(0).poke("hcccc".U)
      dut.io.writeBackBufResp_s3.bits.data(1).poke("hdddd".U)
      dut.io.dirResp_s3.valid.poke(true.B)
      dut.io.dirResp_s3.bits.hit.poke(false.B) // live directory is not the saved victim
      dut.io.mshrAlloc_s3.valid.expect(false.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.chiTXDATTask.valid.expect(true.B)
      dut.io.chiTXDATTask.bits.data.data(0).expect("hcccc".U)
      dut.io.chiTXDATTask.bits.data.data(1).expect("hdddd".U)
      dut.io.nestedwb.bits.bInvDirty.expect(true.B)
      dut.io.snoopDataDone.valid.expect(false.B) // this is an MSHR-owned slot, not a pool slot
    }
  }

  it should "hold an upstream response through two not-ready cycles" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.cchiTXRSPTask.ready.poke(false.B)
      drive(dut, InternalOpcode.Evict, hit = false)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      // s4 retry: still valid, still not accepted
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.statusVecToTX(1).valid.expect(true.B)
      dut.io.statusVecToTX(1).bits.txTarget.expect((1 << TxTarget.CchiRsp).U)
      dut.clock.step()
      // s5 retry: release the queue, exactly one fire
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.statusVecToTX(2).bits.txTarget.expect((1 << TxTarget.CchiRsp).U)
      dut.io.cchiTXRSPTask.ready.poke(true.B)
      var fires = 0
      if (dut.io.cchiTXRSPTask.valid.peek().litToBoolean &&
          dut.io.cchiTXRSPTask.ready.peek().litToBoolean) fires += 1
      dut.clock.step()
      dut.io.cchiTXRSPTask.valid.expect(false.B)
      fires shouldBe 1
    }
  }

  it should "hold an s5 response for eight stalled cycles and fire exactly once" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.cchiTXRSPTask.ready.poke(false.B)
      drive(dut, InternalOpcode.Evict, hit = false)
      dut.io.taskFromArb_s2.bits.txnID.poke(17.U)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      for (_ <- 0 until 8) {
        dut.io.cchiTXRSPTask.valid.expect(true.B)
        dut.io.cchiTXRSPTask.bits.txnID.expect(17.U)
        dut.clock.step()
      }
      dut.io.cchiTXRSPTask.ready.poke(true.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.clock.step()
      dut.io.cchiTXRSPTask.valid.expect(false.B)
      dut.clock.step(3)
      dut.io.cchiTXRSPTask.valid.expect(false.B)
    }
  }

  it should "capture DataStorage data and error once during an s5 stall" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.cchiTXDATTask.ready.poke(false.B)
      drive(dut, InternalOpcode.ReadOnce, hit = true)
      dut.io.taskFromArb_s2.bits.txnID.poke(18.U)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.dsRdata_s5.data(0).poke("h1111".U)
      dut.io.dsRdata_s5.data(1).poke("h2222".U)
      dut.io.dsError_s5.poke(true.B)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.clock.step()
      dut.io.dsRdata_s5.data(0).poke("hdead".U)
      dut.io.dsRdata_s5.data(1).poke("hbeef".U)
      dut.io.dsError_s5.poke(false.B)
      for (_ <- 0 until 8) {
        dut.io.cchiTXDATTask.valid.expect(true.B)
        dut.io.cchiTXDATTask.bits.task.txnID.expect(18.U)
        dut.io.cchiTXDATTask.bits.task.corrupt.expect(true.B)
        dut.io.cchiTXDATTask.bits.data.data(0).expect("h1111".U)
        dut.io.cchiTXDATTask.bits.data.data(1).expect("h2222".U)
        dut.clock.step()
      }
      dut.io.cchiTXDATTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.cchiTXDATTask.valid.expect(false.B)
    }
  }

  it should "hold a replayed CompData through two not-ready cycles" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.cchiTXDATTask.ready.poke(false.B)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.txnID.poke(20.U)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.way.poke(1.U)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.I)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.refillBufResp_s3.bits.data(0).poke("h1111".U)
      dut.io.refillBufResp_s3.bits.data(1).poke("h2222".U)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.replResp_s3.valid.poke(false.B)
      dut.io.refillBufResp_s3.valid.poke(false.B)
      // s4 retry: the captured refill data is still offered
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.data.data(0).expect("h1111".U)
      dut.io.cchiTXDATTask.ready.poke(false.B)
      dut.clock.step()
      // s5 retry: release the queue, exactly one fire with the refill data
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.data.data(1).expect("h2222".U)
      dut.io.cchiTXDATTask.bits.task.txnID.expect(20.U)
      dut.io.cchiTXDATTask.ready.poke(true.B)
      dut.io.mshrDone.valid.expect(true.B)
      dut.clock.step()
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
    }
  }

  it should "complete Home and DCT exactly once under independent backpressure" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.chiDCTTask.ready.poke(false.B)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Snp)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.Snoop)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.replaceData.poke(true.B)
      dut.io.taskFromArb_s2.bits.chiOpcode.poke(DownstreamSnoopOpcode.SnpSharedFwd)
      dut.io.taskFromArb_s2.bits.srcID.poke(4.U)
      dut.io.taskFromArb_s2.bits.txnID.poke(6.U)
      dut.io.taskFromArb_s2.bits.fwdNID.poke(9.U)
      dut.io.taskFromArb_s2.bits.fwdTxnID.poke(10.U)
      dut.io.taskFromArb_s2.bits.txTarget.poke(
        ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat) | (1 << TxTarget.Dct)).U)
      dut.io.dirResp_s3.valid.poke(true.B)
      dut.io.dirResp_s3.bits.hit.poke(true.B)
      dut.io.dirResp_s3.bits.way.poke(1.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.dirResp_s3.bits.meta.client.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(true.B)
      dut.io.writeBackBufResp_s3.bits.data(0).poke("h1111".U)
      dut.io.writeBackBufResp_s3.bits.data(1).poke("h2222".U)
      // Home can commit while DCT is stalled. Both producers offer stable
      // valid independently of the other consumer's ready signal.
      dut.io.chiTXDATTask.valid.expect(true.B)
      dut.io.chiDCTTask.valid.expect(true.B)
      dut.io.chiTXDATTask.bits.task.chiOpcode.expect(DownstreamDataOpcode.SnpRespDataFwded)
      dut.io.statusVecToTX(0).bits.txTarget.expect(
        ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat) | (1 << TxTarget.Dct)).U)
      dut.clock.step() // Home fires once
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(false.B)
      for (cycle <- 0 until 8) {
        dut.io.chiTXDATTask.ready.poke((cycle % 2 == 0).B)
        dut.io.chiTXDATTask.valid.expect(false.B)
        dut.io.chiDCTTask.valid.expect(true.B)
        dut.io.chiDCTTask.bits.task.tgtID.expect(9.U)
        dut.io.chiDCTTask.bits.task.txnID.expect(10.U)
        dut.io.chiDCTTask.bits.task.resp.expect(1.U)
        dut.io.chiDCTTask.bits.data.data(1).expect("h2222".U)
        dut.io.mshrDone.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.chiDCTTask.ready.poke(true.B)
      dut.io.mshrDone.valid.expect(true.B)
      dut.clock.step()
      dut.io.chiTXDATTask.valid.expect(false.B)
      dut.io.chiDCTTask.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
    }
  }

  it should "keep back-to-back deferred reads distinct" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      // first hit
      drive(dut, InternalOpcode.ReadOnce, hit = true)
      dut.io.taskFromArb_s2.bits.txnID.poke(100.U)
      dut.clock.step()
      // second hit one cycle later
      drive(dut, InternalOpcode.ReadOnce, hit = true)
      dut.io.taskFromArb_s2.bits.set.poke(2.U)
      dut.io.taskFromArb_s2.bits.txnID.poke(200.U)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      // first task reaches s5 with its own data
      dut.io.dsRdata_s5.data(0).poke("haaa".U)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.task.txnID.expect(100.U)
      dut.io.cchiTXDATTask.bits.data.data(0).expect("haaa".U)
      dut.clock.step()
      // second task reaches s5 with its own data
      dut.io.dsRdata_s5.data(0).poke("hbbb".U)
      dut.io.cchiTXDATTask.valid.expect(true.B)
      dut.io.cchiTXDATTask.bits.task.txnID.expect(200.U)
      dut.io.cchiTXDATTask.bits.data.data(0).expect("hbbb".U)
      dut.clock.step()
      dut.io.cchiTXDATTask.valid.expect(false.B)
    }
  }

  it should "hold a downstream Snoop response through two not-ready cycles" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.chiTXRSPTask.ready.poke(false.B)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Snp)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.Snoop)
      dut.io.taskFromArb_s2.bits.chiOpcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.taskFromArb_s2.bits.srcID.poke(4.U)
      dut.io.taskFromArb_s2.bits.txnID.poke(6.U)
      dut.io.dirResp_s3.valid.poke(true.B)
      dut.io.dirResp_s3.bits.hit.poke(true.B)
      dut.io.dirResp_s3.bits.way.poke(1.U)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.SC)
      dut.io.dirResp_s3.bits.meta.client.poke(false.B)
      dut.io.chiTXRSPTask.valid.expect(true.B)
      dut.io.chiTXRSPTask.bits.resp.expect(1.U)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.chiTXRSPTask.valid.expect(true.B)
      dut.clock.step()
      dut.io.chiTXRSPTask.valid.expect(true.B)
      dut.io.chiTXRSPTask.bits.tgtID.expect(4.U)
      dut.io.chiTXRSPTask.bits.chiOpcode.expect(DownstreamResponseOpcode.SnpResp)
      dut.io.chiTXRSPTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.chiTXRSPTask.valid.expect(false.B)
    }
  }
}

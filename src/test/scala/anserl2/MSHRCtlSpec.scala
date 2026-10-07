package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MSHRCtlSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def init(dut: MSHRCtl, p: CacheParams): Unit = {
    dut.io.mshrAlloc_s3.valid.poke(false.B)
    dut.io.aMergeTask.valid.poke(false.B)
    dut.io.chiRXRSP.valid.poke(false.B)
    dut.io.chiRXDAT.valid.poke(false.B)
    dut.io.replResp.valid.poke(false.B)
    dut.io.victimDataReady.valid.poke(false.B)
    dut.io.victimReleaseDone.valid.poke(false.B)
    dut.io.chiTXREQTask.ready.poke(true.B)
    dut.io.chiTXRSP.ready.poke(true.B)
    dut.io.mshrTask.ready.poke(true.B)
    dut.io.cchiSnoopTask.ready.poke(true.B)
    dut.io.snpResp.valid.poke(false.B)
    dut.io.snpDataResp.valid.poke(false.B)
    for (i <- 0 until p.mshrCount) {
      dut.io.upRespInfo(i).valid.poke(false.B)
    }
    for (i <- 0 until p.mshrCount) {
      dut.io.free(i).poke(false.B)
      dut.io.msInfo(i).valid.expect(false.B)
    }
  }

  private def driveAlloc(dut: MSHRCtl, set: Int, tag: Int, hit: Boolean): Unit = {
    dut.io.mshrAlloc_s3.bits.task.set.poke(set.U)
    dut.io.mshrAlloc_s3.bits.task.tag.poke(tag.U)
    dut.io.mshrAlloc_s3.bits.task.fromL2pft.poke(false.B)
    dut.io.mshrAlloc_s3.bits.dirResult.set.poke(set.U)
    dut.io.mshrAlloc_s3.bits.dirResult.way.poke(1.U)
    dut.io.mshrAlloc_s3.bits.dirResult.tag.poke(tag.U)
    dut.io.mshrAlloc_s3.bits.dirResult.hit.poke(hit.B)
    dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.I)
  }

  /** Allocate a cacheable read miss and step once so the entry is live. */
  private def allocReadMiss(dut: MSHRCtl, id: Int, set: Int, tag: Int): Unit = {
    driveAlloc(dut, set, tag, hit = false)
    dut.io.mshrAlloc_s3.valid.poke(true.B)
    dut.clock.step()
    dut.io.mshrAlloc_s3.valid.poke(false.B)
  }

  /** Feed both downstream CompData beats for one entry. */
  private def feedBeats(dut: MSHRCtl, id: Int, dbID: Int, homeNID: Int): Unit = {
    feedDat(dut, id, dbID, homeNID, DownstreamDataOpcode.CompData)
  }

  private def feedDat(dut: MSHRCtl, id: Int, dbID: Int, homeNID: Int, opcode: UInt): Unit = {
    dut.io.chiRXDAT.valid.poke(true.B)
    dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
    dut.io.chiRXDAT.bits.txnID.poke(id.U)
    dut.io.chiRXDAT.bits.opcode.poke(opcode)
    dut.io.chiRXDAT.bits.dbID.poke(dbID.U)
    dut.io.chiRXDAT.bits.homeNID.poke(homeNID.U)
    dut.io.chiRXDAT.bits.dataID.poke(0.U)
    dut.clock.step()
    dut.io.chiRXDAT.bits.dataID.poke(2.U)
    dut.clock.step()
    dut.io.chiRXDAT.valid.poke(false.B)
  }

  /** Deliver one non-retry replacement result for an entry. */
  private def driveReplResp(dut: MSHRCtl, id: Int, state: CacheState.Type): Unit = {
    dut.io.replResp.valid.poke(true.B)
    dut.io.replResp.bits.mshrId.poke(id.U)
    dut.io.replResp.bits.meta.state.poke(state)
    dut.clock.step()
    dut.io.replResp.valid.poke(false.B)
  }

  it should "allocate the lowest free MSHR and broadcast its address" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 4)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 2, 0x44, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.io.mshrAllocPtr.expect(0.U)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.msInfo(0).bits.set.expect(2.U)
      dut.io.msInfo(0).bits.tag.expect("h44".U)
      dut.io.msInfo(0).bits.blockRefill.expect(false.B)
      dut.io.msInfo(0).bits.wGrantFirst.expect(false.B)
      dut.io.count.expect(1.U)
    }
  }

  it should "keep the request tag separate from the selected victim tag" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      dut.io.chiTXREQTask.ready.poke(false.B)
      dut.io.mshrTask.ready.poke(false.B)
      dut.io.msInfo(0).bits.tag.expect(3.U)
      dut.io.msInfo(0).bits.metaTag.expect(3.U)
      dut.io.msInfo(0).bits.wReplResp.expect(false.B)

      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.set.poke(0.U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.meta.state.poke(CacheState.UD)
      dut.io.replResp.bits.retry.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)

      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.msInfo(0).bits.dirHit.expect(false.B)
      dut.io.msInfo(0).bits.tag.expect(3.U)
      dut.io.msInfo(0).bits.metaTag.expect("h55".U)
      dut.io.msInfo(0).bits.wReplResp.expect(true.B)
      dut.io.msInfo(0).bits.replaceData.expect(false.B)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      dut.io.msInfo(0).bits.replaceData.expect(true.B)
      dut.io.msInfo(0).bits.metaTag.expect("h55".U)
      dut.io.msInfo(0).bits.tag.expect(3.U)
    }
  }

  it should "write refill beats and schedule a replay after both beats arrive" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(5.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.io.chiRXDAT.bits.data.poke("h1111".U)
      dut.io.refillWrite.valid.expect(true.B)
      dut.io.mshrTask.valid.expect(false.B)
      dut.clock.step()
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.io.chiRXDAT.bits.data.poke("h2222".U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.chiTXRSP.valid.expect(true.B)
      dut.io.chiTXRSP.bits.opcode.expect(DownstreamResponseOpcode.CompAck)
      dut.io.chiTXRSP.bits.tgtID.expect(5.U)
      dut.io.chiTXRSP.bits.txnID.expect(7.U)
      dut.io.mshrTask.bits.mshrTask.expect(true.B)
      dut.io.mshrTask.bits.refill.expect(true.B)
      dut.io.mshrTask.bits.mshrId.expect(0.U)
    }
  }

  it should "record downstream NDERR in replay context" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(5.U)
      dut.io.chiRXDAT.bits.respErr.poke(CompactChiRespErr.NDERR)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.denied.expect(true.B)
    }
  }

  it should "reserve the final MSHR for downstream Snoop traffic" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 1, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.block.blockREQ.expect(true.B)
      dut.io.block.blockSNP.expect(false.B)
    }
  }

  it should "replace prefetch context with a merged demand request" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.StashShared)
      dut.io.mshrAlloc_s3.bits.task.fromL2pft.poke(true.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.aMergeTask.valid.poke(true.B)
      dut.io.aMergeTask.bits.id.poke(0.U)
      dut.io.aMergeTask.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.aMergeTask.bits.task.srcID.poke(3.U)
      dut.io.aMergeTask.bits.task.txnID.poke(9.U)
      dut.io.aMergeTask.bits.task.set.poke(0.U)
      dut.io.aMergeTask.bits.task.tag.poke(3.U)
      dut.clock.step()
      dut.io.aMergeTask.valid.poke(false.B)
      dut.io.msInfo(0).bits.mergeA.expect(true.B)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(5.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.opcode.expect(InternalOpcode.ReadShared)
      dut.io.mshrTask.bits.srcID.expect(3.U)
      dut.io.mshrTask.bits.txnID.expect(9.U)
    }
  }

  it should "delay refill installation until a clean victim is released" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(5.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.meta.state.poke(CacheState.SC)
      dut.io.replResp.bits.retry.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.Evict)
      dut.io.chiTXREQTask.bits.tag.expect("h55".U)
      dut.clock.step()
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.victimReleased.expect(true.B)
    }
  }

  it should "write back a dirty victim before final refill replay" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(5.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.meta.state.poke(CacheState.UD)
      dut.io.replResp.bits.retry.poke(false.B)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.io.victimDataReady.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.releaseVictim.expect(true.B)
      dut.io.mshrTask.bits.chiOpcode.expect(DownstreamDataOpcode.CopyBackWrData)
      dut.io.mshrTask.bits.tgtID.expect(9.U)
      dut.io.mshrTask.bits.txnID.expect(12.U)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(true.B)
      dut.io.victimReleaseDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.victimReleased.expect(true.B)
    }
  }

  it should "write back dirty CMO data before issuing CleanInvalid" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.CleanInvalid)
      dut.io.mshrAlloc_s3.bits.task.set.poke(0.U)
      dut.io.mshrAlloc_s3.bits.task.tag.poke("h10".U)
      dut.io.mshrAlloc_s3.bits.dirResult.hit.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.way.poke(1.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UD)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.releaseVictim.expect(true.B)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(true.B)
      dut.io.victimReleaseDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.CleanInvalid)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.opcode.expect(InternalOpcode.CleanInvalid)
    }
  }

  it should "reissue a request after RetryAck and matching PCrdGrant" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 1, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.RetryAck)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(5.U)
      dut.io.chiRXRSP.bits.pCrdType.poke(3.U)
      dut.clock.step()
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.allowRetry.expect(false.B)
      dut.io.chiTXREQTask.bits.pCrdType.expect(3.U)
    }
  }

  it should "probe an L1D client before replaying an ordinary read" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    test(new MSHRCtl(c, ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrAlloc_s3.bits.task.set.poke(1.U)
      dut.io.mshrAlloc_s3.bits.task.tag.poke("h22".U)
      dut.io.mshrAlloc_s3.bits.dirResult.hit.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.cchiSnoopTask.valid.expect(true.B)
      dut.io.cchiSnoopTask.bits.chiOpcode.expect(CompactChiOpcode.Snp.SnpToShared)
    }
  }

  it should "emit an upstream Snoop task for an allocated client probe" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    test(new MSHRCtl(c, ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Snp)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.Snoop)
      dut.io.mshrAlloc_s3.bits.task.chiOpcode.poke(DownstreamSnoopOpcode.SnpShared)
      dut.io.mshrAlloc_s3.bits.task.set.poke(1.U)
      dut.io.mshrAlloc_s3.bits.task.tag.poke("h22".U)
      dut.io.mshrAlloc_s3.bits.dirResult.hit.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.way.poke(0.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.io.cchiSnoopTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.upRespInfo(0).valid.poke(true.B)
      dut.io.upRespInfo(0).bits.set.poke(1.U)
      dut.io.upRespInfo(0).bits.tag.poke("h22".U)
      dut.io.cchiSnoopTask.valid.expect(false.B)
      dut.io.upRespInfo(0).valid.poke(false.B)
      dut.io.cchiSnoopTask.valid.expect(true.B)
      dut.io.cchiSnoopTask.bits.targetID.expect(0.U)
      dut.io.cchiSnoopTask.bits.snoopTxnID.expect(0.U)
    }
  }

  it should "reuse an MSHR released in the same cycle" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 1, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      // complete the read-miss sub-transactions: both beats, the replay
      // task, the replacement result, and the downstream CompAck
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.clock.step() // replay task fires (mshrTask.ready is high)
      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.meta.state.poke(CacheState.I)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.clock.step() // CompAck fires and retires s_rcompack
      // a bare completion pulse may not free the entry early: only the full
      // bitmap releases it (MSHR doc 4.8)
      dut.io.msInfo(0).valid.expect(true.B)
      // release and reuse in the same cycle; allocation wins
      dut.io.free(0).poke(true.B)
      driveAlloc(dut, 1, 2, hit = true)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.io.mshrAllocPtr.expect(0.U)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.msInfo(0).bits.set.expect(1.U)
      dut.io.msInfo(0).bits.dirHit.expect(true.B)
      dut.io.count.expect(1.U)
    }
  }

  it should "not release before both grant beats arrive" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.free(0).poke(false.B)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // replay fires
      driveReplResp(dut, 0, CacheState.I)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
    }
  }

  it should "not release before the downstream CompAck is sent" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.chiTXRSP.ready.poke(false.B)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // replay fires
      driveReplResp(dut, 0, CacheState.I)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.chiTXRSP.valid.expect(true.B)
      dut.io.chiTXRSP.ready.poke(true.B)
      dut.clock.step()
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
      dut.io.free(0).poke(false.B)
    }
  }

  it should "retain a one-cycle replay completion until a delayed CompAck fires" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      dut.io.chiTXRSP.ready.poke(false.B)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // refill replay fires
      driveReplResp(dut, 0, CacheState.I)
      dut.io.free(0).poke(true.B)
      dut.io.msInfo(0).bits.willFree.expect(false.B)
      dut.clock.step()
      dut.io.free(0).poke(false.B)
      dut.clock.step(4)
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.msInfo(0).bits.willFree.expect(false.B)
      dut.io.chiTXRSP.valid.expect(true.B)
      dut.io.chiTXRSP.ready.poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).bits.willFree.expect(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
    }
  }

  it should "not release before the refill replay is scheduled" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrTask.ready.poke(false.B)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      driveReplResp(dut, 0, CacheState.I)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.ready.poke(true.B)
      dut.clock.step()
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
      dut.io.free(0).poke(false.B)
    }
  }

  it should "not release before the replacement result arrives" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // replay fires
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.free(0).poke(false.B)
      driveReplResp(dut, 0, CacheState.I)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
    }
  }

  it should "not release before the replace Snoop is sent and acknowledged" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    test(new MSHRCtl(c, ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 1, 0x22, hit = true)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(false.B)
      // hold the reverse Snoop: the entry may not free
      dut.io.cchiSnoopTask.ready.poke(false.B)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.free(0).poke(false.B)
      // send the Snoop but hold its response
      dut.io.cchiSnoopTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.free(0).poke(false.B)
      // SnpResp acknowledges the probe; the probe replay then completes
      dut.io.snpResp.valid.poke(true.B)
      dut.io.snpResp.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.snpResp.valid.poke(false.B)
      dut.io.free(0).poke(true.B)
      dut.clock.step() // probe replay fires
      dut.clock.step() // release settles
      dut.io.msInfo(0).valid.expect(false.B)
    }
  }

  it should "not release a dirty victim before its writeback chain completes" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // replay fires
      driveReplResp(dut, 0, CacheState.UD)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      // the blocked replay produced no MainPipe completion, so the entry
      // stays allocated even with the latch set
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.free(0).poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.WriteBackFull)
      dut.clock.step() // WBF sent
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.releaseVictim.expect(true.B)
      dut.clock.step() // CopyBackWrData handed to MainPipe
      dut.io.victimReleaseDone.valid.poke(true.B)
      dut.io.victimReleaseDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(false.B)
      // the re-armed refill replay fires; only its completion frees the entry
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.victimReleased.expect(true.B)
      dut.clock.step() // re-replay fires
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
      dut.io.free(0).poke(false.B)
    }
  }

  it should "not release a CMO before CompCMO is scheduled" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.CleanInvalid)
      dut.io.mshrAlloc_s3.bits.task.set.poke(0.U)
      dut.io.mshrAlloc_s3.bits.task.tag.poke("h10".U)
      dut.io.mshrAlloc_s3.bits.dirResult.hit.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.way.poke(1.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UD)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.releaseVictim.expect(true.B)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(true.B)
      dut.io.victimReleaseDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.CleanInvalid)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      // hold the CompCMO replay: no release
      dut.io.mshrTask.ready.poke(false.B)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.ready.poke(true.B)
      dut.clock.step()
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
      dut.io.free(0).poke(false.B)
    }
  }

  it should "not release a retried request before it completes" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 1)
      dut.clock.step() // first acquire fires
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.RetryAck)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(5.U)
      dut.io.chiRXRSP.bits.pCrdType.poke(3.U)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      // no PCrdGrant yet and no response: the entry stays allocated
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.free(0).poke(false.B)
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.allowRetry.expect(false.B)
      dut.io.chiTXREQTask.bits.pCrdType.expect(3.U)
      dut.clock.step() // reissued
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // replay fires
      driveReplResp(dut, 0, CacheState.I)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
    }
  }

  it should "issue the downstream CMO only after the nested Snoop acknowledges" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    test(new MSHRCtl(c, ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.CleanShared)
      dut.io.mshrAlloc_s3.bits.task.set.poke(0.U)
      dut.io.mshrAlloc_s3.bits.task.tag.poke("h10".U)
      dut.io.mshrAlloc_s3.bits.dirResult.hit.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.way.poke(1.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.SC)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(false.B)
      // the reverse Snoop is outstanding: no downstream CMO request yet
      dut.io.chiTXREQTask.valid.expect(false.B)
      dut.io.cchiSnoopTask.valid.expect(true.B)
      dut.io.cchiSnoopTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.cchiSnoopTask.valid.expect(false.B)
      dut.io.chiTXREQTask.valid.expect(false.B)
      dut.io.snpResp.valid.poke(true.B)
      dut.io.snpResp.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.snpResp.valid.poke(false.B)
      // Snoop acknowledged: the CleanShared request may now go out
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.CleanShared)
    }
  }

  it should "complete a separated response only after both halves arrive" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      // data half only: no completion, so no replay and no CompAck
      feedDat(dut, 0, dbID = 7, homeNID = 5, DownstreamDataOpcode.DataSepResp)
      dut.io.mshrTask.valid.expect(false.B)
      dut.io.chiTXRSP.valid.expect(false.B)
      // completion half on the RSP channel routes the CompAck from RSP
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.RespSepData)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(11.U)
      dut.io.chiRXRSP.bits.dbID.poke(13.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.chiTXRSP.valid.expect(true.B)
      dut.io.chiTXRSP.bits.opcode.expect(DownstreamResponseOpcode.CompAck)
      dut.io.chiTXRSP.bits.tgtID.expect(11.U)
      dut.io.chiTXRSP.bits.txnID.expect(13.U)
      dut.io.mshrTask.valid.expect(true.B)
    }
  }

  it should "route the CompAck from Comp for a MakeUnique miss" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.MakeUnique)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.clock.step() // acquire fires
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(11.U)
      dut.io.chiRXRSP.bits.dbID.poke(13.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.chiTXRSP.valid.expect(true.B)
      dut.io.chiTXRSP.bits.tgtID.expect(11.U)
      dut.io.chiTXRSP.bits.txnID.expect(13.U)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.opcode.expect(InternalOpcode.MakeUnique)
    }
  }

  it should "consume the clean-victim Evict Comp without a CompAck" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // replay fires
      driveReplResp(dut, 0, CacheState.SC)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.Evict)
      dut.clock.step() // Evict sent
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      // the Evict completion retires w_releaseack; Evict sends no CompAck
      dut.io.chiTXRSP.valid.expect(false.B)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
      dut.io.free(0).poke(false.B)
    }
  }

  it should "propagate NDERR from Comp into the replay context" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.MakeUnique)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.respErr.poke(CompactChiRespErr.NDERR)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.denied.expect(true.B)
    }
  }

  it should "propagate DERR from CompData into the replay context" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.respErr.poke(CompactChiRespErr.DERR)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.corrupt.expect(true.B)
      dut.io.mshrTask.bits.denied.expect(false.B)
    }
  }

  it should "invalidate the old alias with an alias-mismatch probe" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    test(new MSHRCtl(c, ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 1, 0x22, hit = true)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrAlloc_s3.bits.task.alias.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.alias.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.SC)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.mshrAlloc_s3.bits.task.alias.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.alias.poke(false.B)
      // the mismatch is broadcast and the probe invalidates the old alias
      dut.io.msInfo(0).bits.aliasTask.expect(true.B)
      dut.io.cchiSnoopTask.valid.expect(true.B)
      dut.io.cchiSnoopTask.bits.chiOpcode.expect(CompactChiOpcode.Snp.SnpToInvalid)
      dut.io.cchiSnoopTask.ready.poke(true.B)
      dut.clock.step()
      // after the probe retires, the replay resolves the alias
      dut.io.snpResp.valid.poke(true.B)
      dut.io.snpResp.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.snpResp.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.mshrTask.expect(true.B)
      // the dirty data the old alias returned stays in the WBB context
      dut.io.mshrTask.bits.replaceData.expect(false.B)
    }
  }

  it should "probe the client with SnpToClean for a client-owned CleanShared" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams()
    test(new MSHRCtl(c, ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.CleanShared)
      dut.io.mshrAlloc_s3.bits.task.set.poke(0.U)
      dut.io.mshrAlloc_s3.bits.task.tag.poke("h10".U)
      dut.io.mshrAlloc_s3.bits.dirResult.hit.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.way.poke(1.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UD)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(false.B)
      dut.io.cchiSnoopTask.valid.expect(true.B)
      dut.io.cchiSnoopTask.bits.chiOpcode.expect(CompactChiOpcode.Snp.SnpToClean)
    }
  }

  it should "progress mixed transactions independently" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 4)
    test(new MSHRCtl(CompactChiParams(), ChiParams(), p)) { dut =>
      init(dut, p)
      // entry 0: a read miss held at its downstream CompAck
      dut.io.chiTXRSP.ready.poke(false.B)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // entry 0 replay fires; CompAck waits, ready low
      driveReplResp(dut, 0, CacheState.I)
      // entry 1: a dirty CMO runs its whole victim chain independently
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.CleanInvalid)
      dut.io.mshrAlloc_s3.bits.task.set.poke(1.U)
      dut.io.mshrAlloc_s3.bits.task.tag.poke("h10".U)
      dut.io.mshrAlloc_s3.bits.dirResult.hit.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.way.poke(1.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UD)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(1.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.WriteBackFull)
      dut.io.chiTXREQTask.bits.mshrId.expect(1.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(1.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.releaseVictim.expect(true.B)
      dut.io.mshrTask.bits.mshrId.expect(1.U)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(true.B)
      dut.io.victimReleaseDone.bits.poke(1.U)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.CleanInvalid)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.chiRXRSP.bits.txnID.poke(1.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.clock.step() // CMO replay fires
      dut.io.free(1).poke(true.B)
      dut.clock.step()
      dut.clock.step()
      dut.io.free(1).poke(false.B)
      dut.io.msInfo(1).valid.expect(false.B)
      // entry 0 is still held by its unsent CompAck even with its replay
      // completion latched
      dut.io.free(0).poke(true.B)
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.chiTXRSP.valid.expect(true.B)
      dut.io.chiTXRSP.ready.poke(true.B)
      dut.clock.step()
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
      dut.io.free(0).poke(false.B)
    }
  }
}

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
      dut.io.count.expect(1.U)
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
}

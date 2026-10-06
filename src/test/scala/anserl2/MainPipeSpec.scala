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

  it should "allocate an MSHR for a miss" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = false)
      dut.io.mshrAlloc_s3.valid.expect(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(false.B)
    }
  }

  it should "start a DataStorage read for a local read hit" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.SC)
      dut.io.metaWReq.bits.meta.client.expect(true.B)
    }
  }

  it should "probe L1D before serving a read when the client owns the line" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = true)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.dirResp_s3.bits.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.valid.expect(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
    }
  }

  it should "return DataStorage data after the s5 delay" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.refill.poke(true.B)
      dut.io.taskFromArb_s2.bits.victimReleased.poke(false.B)
      dut.io.replResp_s3.valid.poke(true.B)
      dut.io.replResp_s3.bits.meta.state.poke(CacheState.SC)
      dut.io.refillBufResp_s3.valid.poke(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.cchiTXDATTask.valid.expect(false.B)
      dut.io.metaWReq.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
    }
  }

  it should "capture a dirty victim into WriteBackBuffer" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
      // CleanInvalid removes the line, but a replayed CleanShared that
      // finished its writeback keeps the line shareable
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.CleanShared)
      dut.io.dirResp_s3.bits.meta.state.poke(CacheState.UD)
      dut.io.cchiTXRSPTask.bits.opcode.expect(InternalOpcode.CleanShared)
      dut.io.metaWReq.bits.meta.state.expect(CacheState.SC)
    }
  }

  it should "drain WriteBackFull data into DataStorage" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.Evict, hit = false)
      dut.io.mshrAlloc_s3.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.cchiTXRSPTask.bits.opcode.expect(InternalOpcode.Evict)
    }
  }

  it should "send only CopyBackWrData for a victim release replay" in {    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(true.B)
      dut.io.taskFromArb_s2.bits.releaseVictim.poke(true.B)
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
      dut.io.victimReleaseDone.valid.expect(true.B)
      dut.io.victimReleaseDone.bits.expect(2.U)
      dut.io.chiTXDATTask.ready.poke(true.B)
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.victimReleaseDone.valid.expect(false.B)
    }
  }

  it should "write Snoop-returned WriteBackBuffer data into DataStorage" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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

  it should "hold an upstream response through two not-ready cycles" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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

  it should "hold a replayed CompData through two not-ready cycles" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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

  it should "hold Home and DCT together until both queues accept" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
      // DCT queue is not ready: the pair is held, neither half is offered
      dut.io.chiTXDATTask.valid.expect(false.B)
      dut.io.chiDCTTask.valid.expect(false.B)
      dut.io.statusVecToTX(0).bits.txTarget.expect(
        ((1 << TxTarget.ChiRsp) | (1 << TxTarget.ChiDat) | (1 << TxTarget.Dct)).U)
      dut.io.chiTXDATTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.dirResp_s3.valid.poke(false.B)
      dut.io.writeBackBufResp_s3.valid.poke(false.B)
      dut.io.chiTXDATTask.valid.expect(false.B)
      dut.io.chiDCTTask.valid.expect(false.B)
      dut.io.chiDCTTask.ready.poke(true.B)
      // both fire in the same cycle at s4
      dut.io.chiTXDATTask.bits.task.chiOpcode.expect(DownstreamDataOpcode.SnpRespDataFwded)
      dut.io.chiDCTTask.bits.task.tgtID.expect(9.U)
      dut.io.chiDCTTask.bits.task.txnID.expect(10.U)
      dut.io.mshrDone.valid.expect(true.B)
      dut.clock.step()
      dut.io.chiTXDATTask.valid.expect(false.B)
      dut.io.chiDCTTask.valid.expect(false.B)
      dut.io.mshrDone.valid.expect(false.B)
    }
  }

  it should "keep back-to-back deferred reads distinct" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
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

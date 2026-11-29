package anserl2

import anserl2.compactchi._

import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MSHRCtlSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def init(dut: MSHRCtl, p: CacheParams): Unit = {
    dut.io.sliceId.poke(0.U)
    dut.io.mshrAlloc_s3.valid.poke(false.B)
    dut.io.aMergeTask.valid.poke(false.B)
    dut.io.chiRXRSP.valid.poke(false.B)
    dut.io.chiRXDAT.valid.poke(false.B)
    dut.io.chiRXDAT.bits.dataCheck.poke(((BigInt(1) << ChiParams().dataCheckBits) - 1).U)
    dut.io.chiRXDAT.bits.poison.poke(0.U)
    dut.io.replResp.valid.poke(false.B)
    dut.io.victimDataReady.valid.poke(false.B)
    dut.io.victimDataDone.valid.poke(false.B)
    dut.io.victimInvalidateDone.valid.poke(false.B)
    dut.io.chiTXREQTask.ready.poke(true.B)
    dut.io.chiTXRSP.ready.poke(true.B)
    dut.io.mshrTask.ready.poke(true.B)
    dut.io.cchiSnoopTask.ready.poke(true.B)
    dut.io.snpResp.valid.poke(false.B)
    dut.io.snpDataResp.valid.poke(false.B)
    dut.io.snoopAllocation.valid.poke(false.B)
    dut.io.nestedwb.valid.poke(false.B)
    dut.io.nestedwb.bits.cSetDirty.poke(false.B)
    dut.io.nestedwb.bits.cRetainClient.poke(false.B)
    dut.io.nestedwb.bits.bInvDirty.poke(false.B)
    dut.io.nestedwb.bits.bToClean.poke(false.B)
    dut.io.nestedwb.bits.bToShared.poke(false.B)
    dut.io.nestedwb.bits.bToInvalid.poke(false.B)
    for (i <- 0 until p.mshrCount) dut.io.nestedSnoopPending(i).poke(false.B)
    for (i <- 0 until p.wbbReserved) dut.io.wbfInfo(i).valid.poke(false.B)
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

  private def expectVictimRequest(dut: MSHRCtl, opcode: UInt): Unit = {
    dut.io.mshrTask.valid.expect(true.B)
    dut.io.mshrTask.bits.sendVictimReq.expect(true.B)
    dut.io.mshrTask.bits.chiOpcode.expect(opcode)
    dut.io.chiTXREQTask.valid.expect(false.B)
  }

  /** MSHRCtl snoop path through the Compact CHI SNP encoder. */
  private class AliasSnoopPath(c: CompactChiParams, d: ChiParams, p: CacheParams) extends Module {
    val io = IO(new Bundle {
      val sliceId = Input(UInt(p.sliceBits.W))
      val alloc = Flipped(Valid(new MSHRRequest(p)))
      val msInfo = Output(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
      val snp = Decoupled(new CompactChiSnpFlit(c))
    })
    val mshr = Module(new MSHRCtl(c, d, p))
    val txSnp = Module(new CCHITXSNP(c))
    mshr.io.sliceId := io.sliceId
    mshr.io.mshrAlloc_s3 := io.alloc
    io.msInfo := mshr.io.msInfo
    mshr.io.free := VecInit(Seq.fill(p.mshrCount)(false.B))
    mshr.io.chiRXRSP := 0.U.asTypeOf(Valid(new chi.CHIRSP(d)))
    mshr.io.chiRXDAT := 0.U.asTypeOf(Valid(new chi.CHIDAT(d)))
    mshr.io.replResp := 0.U.asTypeOf(Valid(new ReplacerResult(p)))
    mshr.io.aMergeTask := 0.U.asTypeOf(Valid(new AMergeTask(p)))
    mshr.io.snpResp := 0.U.asTypeOf(Valid(new CCHISnoopResp(c)))
    mshr.io.snpDataResp := 0.U.asTypeOf(Valid(new CCHIDataResp(c)))
    mshr.io.snoopAllocation := 0.U.asTypeOf(Valid(new SnoopAllocation(p)))
    mshr.io.nestedwb := 0.U.asTypeOf(Valid(new NestedWriteback(p)))
    mshr.io.nestedSnoopPending := VecInit(Seq.fill(p.mshrCount)(false.B))
    mshr.io.wbfInfo := VecInit(Seq.fill(p.wbbReserved)(0.U.asTypeOf(Valid(new WBBInfo(p)))))
    mshr.io.upRespInfo := VecInit(Seq.fill(p.mshrCount)(0.U.asTypeOf(Valid(new UpstreamRespInfo(p)))))
    mshr.io.victimDataReady := 0.U.asTypeOf(Valid(UInt(p.mshrBits.W)))
    mshr.io.victimDataDone := 0.U.asTypeOf(Valid(UInt(p.mshrBits.W)))
    mshr.io.victimInvalidateDone := 0.U.asTypeOf(Valid(UInt(p.mshrBits.W)))
    mshr.io.chiTXREQTask.ready := true.B
    mshr.io.chiTXRSP.ready := true.B
    mshr.io.mshrTask.ready := true.B
    mshr.io.cchiSnoopTask <> txSnp.io.task
    io.snp <> txSnp.io.snp
    txSnp.io.l2NodeId := 0.U
  }

  it should "retain Snoop response tags across channels" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    for (withData <- Seq(false, true)) {
      test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
        init(dut, p)
        driveAlloc(dut, 0, 7, hit = true)
        dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
        dut.io.mshrAlloc_s3.bits.task.srcID.poke(2.U)
        dut.io.mshrAlloc_s3.bits.task.traceTag.poke(false.B)
        dut.io.mshrAlloc_s3.bits.task.upstreamTraceTag.poke(false.B)
        dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UC)
        dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
        dut.io.mshrAlloc_s3.bits.dirResult.meta.clientID.poke(3.U)
        dut.io.mshrTask.ready.poke(false.B)
        dut.io.mshrAlloc_s3.valid.poke(true.B)
        dut.clock.step()
        dut.io.mshrAlloc_s3.valid.poke(false.B)
        dut.clock.step(3)
        if (withData) {
          dut.io.snpDataResp.valid.poke(true.B)
          dut.io.snpDataResp.bits.txnID.poke(0.U)
          for (beat <- 0 until 2) {
            dut.io.snpDataResp.bits.dataID.poke(beat.U)
            dut.io.snpDataResp.bits.traceTag.poke((beat == 0).B)
            dut.clock.step()
          }
          dut.io.snpDataResp.valid.poke(false.B)
        } else {
          dut.io.snpResp.valid.poke(true.B)
          dut.io.snpResp.bits.txnID.poke(0.U)
          dut.io.snpResp.bits.traceTag.poke(true.B)
          dut.clock.step()
          dut.io.snpResp.valid.poke(false.B)
        }
        for (_ <- 0 until 4) {
          dut.io.mshrTask.valid.expect(true.B)
          dut.io.mshrTask.bits.upstreamTraceTag.expect(true.B)
          dut.io.mshrTask.bits.traceTag.expect(true.B)
          dut.clock.step()
        }
      }
    }
  }

  it should "wait for full upgrade data without self-snoop or early beat" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 7, hit = true)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.mshrAlloc_s3.bits.task.srcID.poke(3.U)
      dut.io.mshrAlloc_s3.bits.task.expCompData.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.SC)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.clientID.poke(3.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.clientState.poke(1.U)
      dut.io.mshrTask.ready.poke(false.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.cchiSnoopTask.valid.expect(false.B)
      dut.clock.step(3)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      for (_ <- 0 until 5) {
        dut.io.mshrTask.valid.expect(false.B)
        dut.io.cchiSnoopTask.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.earlyRefill.expect(false.B)
      dut.io.mshrTask.bits.expCompData.expect(false.B)
    }
  }

  it should "restore data response after requester invalidation" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 7, hit = true)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.mshrAlloc_s3.bits.task.srcID.poke(3.U)
      dut.io.mshrAlloc_s3.bits.task.expCompData.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.SC)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.clientID.poke(3.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.clientState.poke(1.U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.clock.step(3)
      dut.io.nestedwb.valid.poke(true.B)
      dut.io.nestedwb.bits.set.poke(0.U)
      dut.io.nestedwb.bits.tag.poke(7.U)
      dut.io.nestedwb.bits.bToInvalid.poke(true.B)
      dut.clock.step()
      dut.io.nestedwb.valid.poke(false.B)
      dut.io.msInfo(0).bits.dirHit.expect(false.B)
      dut.clock.step(3) // accept the replacement probe for the now-missing line
      driveReplResp(dut, 0, CacheState.I)
      dut.clock.step(2)
      dut.io.mshrTask.ready.poke(false.B)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.dirHit.expect(false.B)
      dut.io.mshrTask.bits.earlyRefill.expect(true.B)
      dut.io.mshrTask.bits.expCompData.expect(false.B)
    }
  }

  it should "send one MSHR-indexed acquire after a prolonged queue stall" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.chiTXREQTask.ready.poke(false.B)
      dut.io.mshrAlloc_s3.bits.task.txnID.poke(77.U)
      allocReadMiss(dut, 0, 0, 3)
      for (_ <- 0 until 8) {
        dut.io.chiTXREQTask.valid.expect(true.B)
        dut.io.chiTXREQTask.bits.txnID.expect(0.U)
        dut.io.chiTXREQTask.bits.size.expect(6.U)
        dut.io.chiTXREQTask.bits.off.expect(0.U)
        dut.io.chiTXREQTask.bits.memAttr.expect(13.U)
        dut.clock.step()
      }
      dut.io.chiTXREQTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.chiTXREQTask.valid.expect(false.B)
      dut.clock.step(4)
      dut.io.chiTXREQTask.valid.expect(false.B)
    }
  }

  it should "read granted data for a hit upgrade and preserve dirty state" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = true)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.SC)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.clock.step()
      dut.io.chiRXDAT.bits.resp.poke(6.U)
      feedBeats(dut, 0, 7, 8)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.refill.expect(true.B)
      dut.io.mshrTask.bits.dirHit.expect(true.B)
      dut.io.mshrTask.bits.refillDirty.expect(true.B)
    }
  }

  it should "back off after three retries and resume" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, 0, 0, 3)
      dut.clock.step()
      feedBeats(dut, 0, 7, 8)
      for (_ <- 0 until 3) {
        dut.io.mshrTask.valid.expect(true.B)
        dut.clock.step()
        dut.io.replResp.valid.poke(true.B)
        dut.io.replResp.bits.mshrId.poke(0.U)
        dut.io.replResp.bits.retry.poke(true.B)
        dut.clock.step()
        dut.io.replResp.valid.poke(false.B)
      }
      dut.io.mshrTask.valid.expect(false.B)
      dut.clock.step(19)
      dut.io.mshrTask.valid.expect(false.B)
      dut.clock.step()
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.tag.expect(3.U)
    }
  }

  for (downstream <- Seq(false, true)) {
    it should s"leave alias ownership unchanged for a non-acquiring probe ($downstream)" in {
      val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
      test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
        init(dut, p)
        driveAlloc(dut, 0, 3, hit = true)
        dut.io.mshrAlloc_s3.bits.task.channel.poke(if (downstream) TaskChannel.Snp else TaskChannel.Req)
        dut.io.mshrAlloc_s3.bits.task.opcode.poke(if (downstream) InternalOpcode.Snoop else InternalOpcode.ReadOnce)
        dut.io.mshrAlloc_s3.bits.task.chiOpcode.poke(DownstreamSnoopOpcode.SnpShared)
        dut.io.mshrAlloc_s3.bits.task.alias.poke(0.U)
        dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
        dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UC)
        dut.io.mshrAlloc_s3.bits.dirResult.meta.alias.poke(1.U)
        dut.io.mshrAlloc_s3.valid.poke(true.B)
        dut.clock.step()
        dut.io.mshrAlloc_s3.valid.poke(false.B)
        dut.io.msInfo(0).bits.aliasTask.expect(false.B)
        dut.io.cchiSnoopTask.bits.chiOpcode.expect(CompactChiOpcode.Snp.SnpToShared)
      }
    }
  }

  it should "reissue WriteEvictOrEvict with hints" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, 0, 0, 3)
      feedBeats(dut, 0, 7, 5)
      dut.clock.step()
      driveReplResp(dut, 0, CacheState.SC)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteEvictOrEvict)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.RetryAck)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.pCrdType.poke(3.U)
      dut.clock.step()
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.WriteEvictOrEvict)
      dut.io.chiTXREQTask.bits.allowRetry.expect(false.B)
      dut.io.chiTXREQTask.bits.pCrdType.expect(3.U)
      dut.io.chiTXREQTask.bits.expCompAck.expect(true.B)
      dut.io.chiTXREQTask.bits.likelyShared.expect(true.B)
      dut.io.mshrTask.valid.expect(false.B)
      dut.io.chiTXREQTask.ready.poke(false.B)
      dut.clock.step() // expose and retain the credit-authorized reissue
      dut.io.nestedwb.valid.poke(true.B)
      dut.io.nestedwb.bits.set.poke(0.U)
      dut.io.nestedwb.bits.tag.poke(0.U) // victim snapshot tag
      dut.io.nestedwb.bits.bInvDirty.poke(true.B)
      dut.clock.step()
      dut.io.nestedwb.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.WriteEvictOrEvict)
      dut.io.msInfo(0).bits.wVictimResp.expect(false.B)
    }
  }

  it should "adapt every downstream Snoop row to the correct reverse probe" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      for (row <- SnoopCases.rows; state <- SnoopCases.states.drop(1)) {
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        driveAlloc(dut, 0, 3, hit = true)
        dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Snp)
        dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.Snoop)
        dut.io.mshrAlloc_s3.bits.task.chiOpcode.poke(row.op)
        dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
        dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(state)
        dut.io.mshrAlloc_s3.valid.poke(true.B)
        dut.clock.step()
        dut.io.mshrAlloc_s3.valid.poke(false.B)
        dut.io.cchiSnoopTask.valid.expect(true.B)
        dut.io.cchiSnoopTask.bits.chiOpcode.expect(SnoopCases.reverseOpcode(row.op.litValue.toInt).U)
      }
    }
  }

  it should "accumulate simultaneous RSP and DAT errors for the same owner" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      for ((datError, rspError, denied, corrupt) <- Seq((2, 0, false, true),
        (3, 0, true, true), (0, 3, true, false), (2, 3, true, true))) {
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        allocReadMiss(dut, 0, 0, 3)
        dut.clock.step()
        dut.io.chiRXDAT.valid.poke(true.B)
        dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.DataSepResp)
        dut.io.chiRXDAT.bits.txnID.poke(0.U)
        dut.io.chiRXDAT.bits.dataID.poke(0.U)
        dut.io.chiRXDAT.bits.respErr.poke(0.U)
        dut.clock.step()
        dut.io.chiRXDAT.bits.dataID.poke(2.U)
        dut.io.chiRXDAT.bits.respErr.poke(datError.U)
        dut.io.chiRXRSP.valid.poke(true.B)
        dut.io.chiRXRSP.bits.txnID.poke(0.U)
        dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.RespSepData)
        dut.io.chiRXRSP.bits.respErr.poke(rspError.U)
        dut.clock.step()
        dut.io.chiRXDAT.valid.poke(false.B)
        dut.io.chiRXRSP.valid.poke(false.B)
        dut.io.mshrTask.valid.expect(true.B)
        dut.io.mshrTask.bits.denied.expect(denied.B)
        dut.io.mshrTask.bits.corrupt.expect(corrupt.B)
        dut.io.mshrTask.bits.refill.expect((!denied).B)
      }
    }
  }

  it should "allocate the lowest free MSHR and broadcast its address" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 4)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 2, 0x44, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.io.mshrAllocPtr.expect(0.U)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.msInfo(0).bits.set.expect(2.U)
      dut.io.msInfo(0).bits.tag.expect("h44".U)
      dut.io.msInfo(0).bits.blockRefill.expect(false.B)
      dut.io.msInfo(0).bits.wCompFirst.expect(false.B)
      dut.io.count.expect(1.U)
    }
  }

  it should "keep the request tag separate from the selected victim tag" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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

  it should "route nested writeback by victim tag excluding CMO" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      dut.io.chiTXREQTask.ready.poke(false.B)
      dut.io.mshrTask.ready.poke(false.B)
      dut.io.replResp.bits.tag.poke("h55".U)
      driveReplResp(dut, 0, CacheState.UD)
      dut.io.nestedwb.valid.poke(true.B)
      dut.io.nestedwb.bits.set.poke(0.U)
      dut.io.nestedwb.bits.tag.poke(3.U)
      dut.io.nestedwb.bits.cSetDirty.poke(true.B)
      dut.io.nestedwbDataId.valid.expect(false.B)
      dut.io.nestedwb.bits.tag.poke("h55".U)
      dut.io.nestedwbDataId.valid.expect(true.B)
      dut.io.nestedwbDataId.bits.expect(0.U)
      dut.clock.step()
      dut.io.nestedwb.valid.poke(false.B)
      dut.io.msInfo(0).bits.replaceData.expect(true.B)
      dut.io.msInfo(0).bits.tag.expect(3.U)
      dut.io.msInfo(0).bits.metaTag.expect("h55".U)

      driveAlloc(dut, 1, 0x66, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.CleanInvalid)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UD)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.nestedwb.valid.poke(true.B)
      dut.io.nestedwb.bits.set.poke(1.U)
      dut.io.nestedwb.bits.tag.poke("h66".U)
      dut.io.nestedwbDataId.valid.expect(false.B)
    }
  }

  for (queued <- Seq(false, true)) {
    it should s"preserve reverse Snoop ownership across a relinquishing nested writeback (queued=$queued)" in {
      val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
      test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
        init(dut, p)
        driveAlloc(dut, 0, 3, hit = true)
        val owner = dut.io.mshrAlloc_s3.bits
        owner.task.channel.poke(TaskChannel.Req)
        owner.task.opcode.poke(InternalOpcode.ReadShared)
        owner.task.srcID.poke(1.U)
        owner.dirResult.meta.state.poke(CacheState.UD)
        owner.dirResult.meta.client.poke(true.B)
        owner.dirResult.meta.clientID.poke(2.U)
        owner.dirResult.meta.clientState.poke(2.U)

        // The preceding response holds the reverse Snoop until the client's
        // already outstanding writeback has drained into the live MSHR.
        dut.io.upRespInfo(0).bits.set.poke(0.U)
        dut.io.upRespInfo(0).bits.tag.poke(3.U)
        dut.io.upRespInfo(0).valid.poke(true.B)
        dut.io.mshrAlloc_s3.valid.poke(true.B)
        dut.clock.step()
        dut.io.mshrAlloc_s3.valid.poke(false.B)
        dut.io.cchiSnoopTask.valid.expect(false.B)
        if (queued) {
          dut.io.upRespInfo(0).valid.poke(false.B)
          dut.io.cchiSnoopTask.ready.poke(false.B)
          dut.io.cchiSnoopTask.valid.expect(true.B)
          dut.clock.step()
        }
        dut.io.nestedwb.bits.set.poke(0.U)
        dut.io.nestedwb.bits.tag.poke(3.U)
        dut.io.nestedwb.bits.cSetDirty.poke(true.B)
        dut.io.nestedwb.bits.cRetainClient.poke(false.B)
        dut.io.nestedwb.valid.poke(true.B)
        dut.io.nestedwbDataId.valid.expect(true.B)
        dut.clock.step()
        dut.io.nestedwb.valid.poke(false.B)
        dut.io.upRespInfo(0).valid.poke(false.B)
        if (queued) {
          dut.io.cchiSnoopTask.valid.expect(true.B)
          dut.io.cchiSnoopTask.bits.targetID.expect(2.U)
          dut.io.cchiSnoopTask.ready.poke(true.B)
          dut.clock.step()
          dut.io.mshrTask.valid.expect(false.B)
          dut.io.snpResp.valid.poke(true.B)
          dut.io.snpResp.bits.txnID.poke(0.U)
          dut.io.snpResp.bits.resp.poke(0.U)
          dut.clock.step()
          dut.io.snpResp.valid.poke(false.B)
        }
        dut.io.cchiSnoopTask.valid.expect(false.B)
        dut.io.mshrTask.valid.expect(true.B)
        dut.io.mshrTask.bits.replaceData.expect(true.B)
        dut.io.mshrTask.bits.writeBackId.expect(0.U)
        dut.clock.step()
      }
    }
  }

  it should "consume a nested dirty invalidation before an unsent reverse Snoop" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrAlloc_s3.bits.task.srcID.poke(1.U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)

      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.meta.state.poke(CacheState.UD)
      dut.io.replResp.bits.meta.client.poke(true.B)
      dut.io.replResp.bits.meta.clientID.poke(2.U)
      dut.io.replResp.bits.meta.alias.poke(0.U)
      dut.io.replResp.bits.retry.poke(false.B)
      dut.io.replResp.valid.poke(true.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)

      dut.io.upRespInfo(0).bits.set.poke(0.U)
      dut.io.upRespInfo(0).bits.tag.poke("h55".U)
      dut.io.upRespInfo(0).valid.poke(true.B)
      dut.io.cchiSnoopTask.valid.expect(false.B)
      dut.io.nestedwb.bits.set.poke(0.U)
      dut.io.nestedwb.bits.tag.poke("h55".U)
      dut.io.nestedwb.bits.bInvDirty.poke(true.B)
      dut.io.nestedwb.valid.poke(true.B)
      dut.clock.step()
      dut.io.nestedwb.valid.poke(false.B)
      dut.io.upRespInfo(0).valid.poke(false.B)
      dut.io.cchiSnoopTask.valid.expect(false.B)
      dut.clock.step()
      dut.io.cchiSnoopTask.valid.expect(false.B)
    }
  }

  it should "write refill beats and schedule replay" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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

  it should "withhold early clean permission when the last beat is denied" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, writableRequesters = Set(2))
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrAlloc_s3.bits.task.srcID.poke(2.U)
      dut.io.mshrAlloc_s3.bits.task.off.poke(0.U)
      dut.io.mshrAlloc_s3.valid.poke(true.B); dut.clock.step(); dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U); dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U); dut.io.chiRXDAT.bits.resp.poke(2.U)
      dut.io.chiRXDAT.bits.respErr.poke(0.U); dut.clock.step(); dut.io.chiRXDAT.valid.poke(false.B)
      for (_ <- 0 until 8) { dut.io.mshrTask.valid.expect(false.B); dut.clock.step() }
      dut.io.chiRXDAT.valid.poke(true.B); dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.io.chiRXDAT.bits.respErr.poke(CompactChiRespErr.NDERR); dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B); dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.denied.expect(true.B); dut.io.mshrTask.bits.readSharedRefillUnique.expect(false.B)
    }
  }

  it should "record downstream NDERR in replay context" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 1, hit = false)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.block.blockREQ.expect(true.B)
      dut.io.block.blockSNP.expect(false.B)
    }
  }

  it should "preserve downstream opcode across Retry after prefetch merge" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.StashUnique)
      dut.io.mshrAlloc_s3.bits.task.fromL2pft.poke(true.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(true.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.ReadUnique)
      dut.clock.step()
      dut.io.chiTXREQTask.valid.expect(false.B)

      dut.io.aMergeTask.bits.id.poke(0.U)
      dut.io.aMergeTask.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.aMergeTask.bits.task.srcID.poke(3.U)
      dut.io.aMergeTask.bits.task.txnID.poke(9.U)
      dut.io.aMergeTask.bits.task.set.poke(0.U)
      dut.io.aMergeTask.bits.task.tag.poke(3.U)
      dut.io.aMergeTask.valid.poke(true.B)
      dut.clock.step()
      dut.io.aMergeTask.valid.poke(false.B)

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
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.ReadUnique)
      dut.io.chiTXREQTask.bits.allowRetry.expect(false.B)
      dut.io.chiTXREQTask.bits.pCrdType.expect(3.U)
    }
  }

  for (lateMerge <- Seq(false, true)) {
  it should s"replace prefetch context with a merged demand request (late=$lateMerge)" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.StashShared)
      dut.io.mshrAlloc_s3.bits.task.fromL2pft.poke(true.B)
      dut.io.mshrAlloc_s3.bits.task.pftResp.poke(true.B)
      dut.io.mshrAlloc_s3.bits.task.prefetchSource.poke(prefetch.PrefetchSource.PBOP.U)
      dut.io.mshrAlloc_s3.bits.task.prefetchAddress.poke(0x1040.U)
      dut.io.mshrAlloc_s3.bits.task.prefetchTraceTag.poke(false.B)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.chiTXRSP.ready.poke(false.B)
      if (lateMerge) {
        dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.chiRXDAT.bits.txnID.poke(0.U)
        dut.io.chiRXDAT.bits.dbID.poke(7.U)
        dut.io.chiRXDAT.bits.homeNID.poke(5.U)
        dut.io.chiRXDAT.bits.dataID.poke(0.U)
        dut.io.chiRXDAT.valid.poke(true.B)
        dut.clock.step()
        dut.io.msInfo(0).bits.wCompFirst.expect(true.B)
        dut.io.msInfo(0).bits.prefetchMergeClosed.expect(false.B)
        dut.io.chiRXDAT.bits.dataID.poke(2.U)
      }
      dut.io.aMergeTask.valid.poke(true.B)
      dut.io.aMergeTask.bits.id.poke(0.U)
      dut.io.aMergeTask.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.aMergeTask.bits.task.srcID.poke(3.U)
      dut.io.aMergeTask.bits.task.txnID.poke(9.U)
      dut.io.aMergeTask.bits.task.upstreamTraceTag.poke(true.B)
      dut.io.aMergeTask.bits.task.traceTag.poke(true.B)
      dut.io.chiTXRSP.ready.poke(false.B)
      dut.io.aMergeTask.bits.task.set.poke(0.U)
      dut.io.aMergeTask.bits.task.tag.poke(3.U)
      dut.clock.step()
      dut.io.aMergeTask.valid.poke(false.B)
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.msInfo(0).bits.prefetchMerge.expect(true.B)
      if (!lateMerge) feedBeats(dut, 0, 7, 5)
      dut.io.msInfo(0).bits.prefetchMergeClosed.expect(true.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.opcode.expect(InternalOpcode.ReadShared)
      dut.io.mshrTask.bits.srcID.expect(3.U)
      dut.io.mshrTask.bits.txnID.expect(9.U)
      dut.io.mshrTask.bits.pftResp.expect(true.B)
      dut.io.mshrTask.bits.prefetchSource.expect(prefetch.PrefetchSource.PBOP.U)
      dut.io.mshrTask.bits.prefetchAddress.expect(0x1040.U)
      dut.io.mshrTask.bits.prefetchTraceTag.expect(false.B)
      dut.io.mshrTask.bits.prefetchMergedDemand.expect(true.B)
      dut.io.mshrTask.bits.upstreamTraceTag.expect(true.B)
      dut.io.mshrTask.bits.traceTag.expect(false.B)
      dut.io.chiTXRSP.valid.expect(true.B)
      dut.io.chiTXRSP.bits.traceTag.expect(false.B)
      dut.clock.step() // Dispatch the one-shot merge snapshot to MainPipe.
      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.retry.poke(true.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.prefetchMergedDemand.expect(false.B)
      dut.io.mshrTask.bits.pftResp.expect(true.B)
      dut.io.mshrTask.bits.prefetchAddress.expect(0x1040.U)
    }
  }
  }

  it should "suppress replacement probes during retry backoff" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      allocReadMiss(dut, 0, 0, 3)
      for (_ <- 0 until 3) {
        dut.io.mshrTask.valid.expect(true.B)
        dut.io.mshrTask.bits.replProbe.expect(true.B)
        dut.clock.step()
        dut.io.mshrTask.valid.expect(false.B)
        dut.io.replResp.bits.mshrId.poke(0.U)
        dut.io.replResp.bits.way.poke(0.U)
        dut.io.replResp.bits.retry.poke(true.B)
        dut.io.replResp.valid.poke(true.B)
        dut.clock.step()
        dut.io.replResp.valid.poke(false.B)
      }
      for (_ <- 0 until 20) {
        dut.io.mshrTask.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.replProbe.expect(true.B)
    }
  }

  for (complete <- Seq(false, true)) {
    it should s"schedule a ready refill before a new replacement probe (complete=$complete)" in {
      val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
      test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
        init(dut, p)
        dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
        allocReadMiss(dut, 0, 0, 3)
        dut.io.mshrTask.bits.replProbe.expect(true.B)
        dut.clock.step()
        dut.io.chiRXDAT.valid.poke(true.B)
        dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.chiRXDAT.bits.txnID.poke(0.U)
        dut.io.chiRXDAT.bits.dataID.poke(0.U)
        dut.clock.step()
        dut.io.chiRXDAT.valid.poke(complete.B)
        dut.io.chiRXDAT.bits.dataID.poke(2.U)
        // Make both contenders eligible at the same edge. A full-line replay
        // can otherwise issue before the replacement response arrives.
        dut.io.replResp.valid.poke(true.B)
        dut.io.replResp.bits.mshrId.poke(0.U)
        dut.io.replResp.bits.meta.state.poke(CacheState.I)
        allocReadMiss(dut, 1, 1, 4)
        dut.io.chiRXDAT.valid.poke(false.B)
        dut.io.replResp.valid.poke(false.B)
        dut.io.mshrTask.valid.expect(true.B)
        dut.io.mshrTask.bits.mshrId.expect(0.U)
        dut.io.mshrTask.bits.replProbe.expect(false.B)
        dut.io.mshrTask.bits.earlyRefill.expect((!complete).B)
        dut.io.mshrTask.bits.refillUseReservedWay.expect(complete.B)
        dut.clock.step()
        dut.io.mshrTask.valid.expect(true.B)
        dut.io.mshrTask.bits.mshrId.expect(1.U)
        dut.io.mshrTask.bits.replProbe.expect(true.B)
      }
    }
  }

  it should "probe replacement before early replay and retry the probe" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.mshrAlloc_s3.bits.task.off.poke(0.U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)

      // The probe launches as soon as the miss owns an MSHR entry; it no
      // longer waits for the critical refill beat.
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.replProbe.expect(true.B)
      dut.io.mshrTask.bits.earlyRefill.expect(false.B)
      dut.clock.step()
      dut.io.mshrTask.valid.expect(false.B)

      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(5.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.io.chiRXDAT.bits.data.poke("h1111".U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(false.B) // the probe is already in flight

      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.meta.state.poke(CacheState.I)
      dut.io.replResp.bits.retry.poke(true.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.replProbe.expect(true.B)
      dut.clock.step()

      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.retry.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.replProbe.expect(false.B)
      dut.io.mshrTask.bits.earlyRefill.expect(true.B)
      dut.io.mshrTask.bits.beatMask.expect(1.U)
      dut.clock.step()

      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.io.chiRXDAT.bits.data.poke("h2222".U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.earlyRefill.expect(false.B)
      dut.io.mshrTask.bits.beatMask.expect(2.U)
    }
  }

  it should "prioritize replacement probes across multiple partial refills" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      // Hold the replay port so both probes are visible at once and the
      // priority between the two misses is checked.
      dut.io.mshrTask.ready.poke(false.B)
      for (id <- 0 until 2) {
        driveAlloc(dut, id, 3 + id, hit = false)
        dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
        dut.io.mshrAlloc_s3.bits.task.off.poke(0.U)
        dut.io.mshrAlloc_s3.valid.poke(true.B)
        dut.clock.step()
        dut.io.mshrAlloc_s3.valid.poke(false.B)
      }
      // Both misses probe before any refill beat arrives, oldest first.
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.replProbe.expect(true.B)
      dut.io.mshrTask.bits.mshrId.expect(0.U)
      dut.io.mshrTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.replProbe.expect(true.B)
      dut.io.mshrTask.bits.mshrId.expect(1.U)
      dut.clock.step()
      for (id <- 0 until 2) {
        dut.io.chiRXDAT.valid.poke(true.B)
        dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.chiRXDAT.bits.txnID.poke(id.U)
        dut.io.chiRXDAT.bits.dbID.poke((7 + id).U)
        dut.io.chiRXDAT.bits.homeNID.poke(5.U)
        dut.io.chiRXDAT.bits.dataID.poke(0.U)
        dut.io.chiRXDAT.bits.data.poke((0x1111 + id).U)
        dut.clock.step()
        dut.io.chiRXDAT.valid.poke(false.B)
        dut.io.mshrTask.valid.expect(false.B) // probes already launched
      }
    }
  }

  it should "send the critical refill beat before the full line replay" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.mshrAlloc_s3.bits.task.off.poke("b100000".U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)

      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(5.U)
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.io.chiRXDAT.bits.data.poke("h2222".U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      driveReplResp(dut, 0, CacheState.I)

      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.earlyRefill.expect(true.B)
      dut.io.mshrTask.bits.partialData.expect(true.B)
      dut.io.mshrTask.bits.beatMask.expect(2.U)
      dut.clock.step()

      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.io.chiRXDAT.bits.data.poke("h1111".U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.earlyRefill.expect(false.B)
      dut.io.mshrTask.bits.partialData.expect(false.B)
      dut.io.mshrTask.bits.beatMask.expect(1.U)
    }
  }

  it should "send critical beat past pending victim after Snoop ACK" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.mshrAlloc_s3.bits.task.off.poke("b100000".U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)

      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(5.U)
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.io.chiRXDAT.bits.data.poke("h2222".U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)

      // The replacement picked a dirty line still owned by an upstream client:
      // its reverse Snoop must be acknowledged before the beat can leave.
      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.meta.state.poke(CacheState.UD)
      dut.io.replResp.bits.meta.client.poke(true.B)
      dut.io.replResp.bits.meta.clientID.poke(3.U)
      dut.io.replResp.bits.retry.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(false.B) // the victim is pending and so is its Snoop

      dut.io.snpResp.valid.poke(true.B)
      dut.io.snpResp.bits.txnID.poke(0.U)
      dut.io.snpResp.bits.resp.poke(0.U)
      dut.clock.step()
      dut.io.snpResp.valid.poke(false.B)
      // Capturing the client's data is a separate obligation; it must not
      // hold the critical beat behind the Victim writeback.
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.captureVictim.expect(true.B)
      dut.clock.step()

      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.earlyRefill.expect(true.B)
      dut.io.mshrTask.bits.partialData.expect(true.B)
      dut.io.mshrTask.bits.beatMask.expect(2.U)
      dut.clock.step()

      // Only the missing beat now separates the entry from the full-line replay.
      dut.io.mshrTask.valid.expect(false.B)
    }
  }

  it should "arm client victim once across repeated replacements" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.mshrAlloc_s3.bits.task.off.poke("b100000".U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)

      // Both refill beats complete the read, so the Victim request is the only
      // obligation left once the captured data is ready.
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

      // First replacement result: a dirty line still owned by an upstream
      // client. Arming its Victim clears the reverse-Snoop acknowledgement.
      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.meta.state.poke(CacheState.UD)
      dut.io.replResp.bits.meta.client.poke(true.B)
      dut.io.replResp.bits.meta.clientID.poke(3.U)
      dut.io.replResp.bits.retry.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.io.msInfo(0).bits.wSnoopAckLast.expect(false.B)

      // The client acknowledges the reverse Snoop.
      dut.io.snpResp.valid.poke(true.B)
      dut.io.snpResp.bits.txnID.poke(0.U)
      dut.io.snpResp.bits.resp.poke(0.U)
      dut.clock.step()
      dut.io.snpResp.valid.poke(false.B)
      dut.io.msInfo(0).bits.wSnoopAckLast.expect(true.B)

      // Capturing the victim data releases the first Victim request.
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.msInfo(0).bits.sVictimReq.expect(true.B)
      dut.io.msInfo(0).bits.wSnoopAckLast.expect(true.B)

      // The replay re-enters the Directory with the owner snapshot and returns
      // the same occupied meta. It must not re-arm the victim or drop the
      // Snoop acknowledgement that already arrived.
      dut.io.replResp.valid.poke(true.B)
      dut.io.replResp.bits.mshrId.poke(0.U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.meta.state.poke(CacheState.UD)
      dut.io.replResp.bits.meta.client.poke(true.B)
      dut.io.replResp.bits.meta.clientID.poke(3.U)
      dut.io.replResp.bits.retry.poke(false.B)
      dut.clock.step()
      dut.io.replResp.valid.poke(false.B)
      dut.io.msInfo(0).bits.sVictimReq.expect(true.B)
      dut.io.msInfo(0).bits.wSnoopAckLast.expect(true.B)
      dut.io.mshrTask.valid.expect(false.B)
    }
  }

  it should "delay refill installation until a clean victim is released" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
      dut.io.mshrTask.valid.expect(false.B) // clean data is still required by WriteEvictOrEvict
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteEvictOrEvict)
      dut.io.mshrTask.bits.tag.expect("h55".U)
      dut.io.mshrTask.bits.expCompAck.expect(true.B)
      dut.io.mshrTask.bits.likelyShared.expect(true.B)
      dut.clock.step()
      dut.io.mshrTask.valid.expect(false.B)
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.victimComplete.expect(true.B)
    }
  }

  it should "write back a dirty victim before final refill replay" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.io.mshrTask.bits.chiOpcode.expect(DownstreamDataOpcode.CopyBackWrData)
      dut.io.mshrTask.bits.tgtID.expect(9.U)
      dut.io.mshrTask.bits.txnID.expect(12.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.victimComplete.expect(true.B)
    }
  }

  it should "replay the remaining refill beat when a dirty victim completes as refill becomes eligible" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, observeReplayStalls = true)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = false)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrAlloc_s3.bits.task.off.poke(0.U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)

      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.replResp.bits.tag.poke("h55".U)
      dut.io.replResp.bits.way.poke(1.U)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      driveReplResp(dut, 0, CacheState.UD)
      dut.io.victimDataReady.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.earlyRefill.expect(true.B)
      dut.io.mshrTask.bits.beatMask.expect(1.U)
      dut.clock.step()

      // An overlapping WBF can hold replay while the read CompAck drains.
      val wbf = dut.io.wbfInfo(0)
      wbf.bits.set.poke(0.U)
      wbf.bits.tag.poke(3.U)
      wbf.valid.poke(true.B)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      dut.io.chiTXRSP.valid.expect(true.B)
      dut.clock.step()
      wbf.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.io.victimBlockedRefills.get.expect(0.U)
      dut.clock.step()
      dut.io.victimBlockedRefills.get.expect(1.U)

      wbf.valid.poke(true.B)
      dut.io.victimBlockedRefills.get.expect(0.U)
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      wbf.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.clock.step()

      // The writeback queue accepts the Victim data as the refill can issue.
      dut.io.victimBlockedRefills.get.expect(1.U)
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)

      dut.io.victimBlockedRefills.get.expect(0.U)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.victimComplete.expect(true.B)
      dut.io.mshrTask.bits.earlyRefill.expect(false.B)
      dut.io.mshrTask.bits.beatMask.expect(2.U)
    }
  }

  it should "write back dirty CMO data before issuing CleanInvalid" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)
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

  it should "capture dirty client data before CMO writeback" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 3, hit = true)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.CleanInvalid)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UC)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.clientID.poke(3.U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.cchiSnoopTask.valid.expect(true.B)
      dut.io.cchiSnoopTask.bits.targetID.expect(3.U)
      dut.io.chiTXREQTask.valid.expect(false.B)
      dut.io.snoopAllocation.valid.poke(true.B)
      dut.io.snoopAllocation.bits.owner.poke(0.U)
      dut.io.snoopAllocation.bits.dataId.poke(2.U)
      dut.clock.step()
      dut.io.snoopAllocation.valid.poke(false.B)
      dut.io.snpDataResp.valid.poke(true.B)
      dut.io.snpDataResp.bits.txnID.poke(0.U) // pool controller has translated the ID
      dut.io.snpDataResp.bits.resp.poke(4.U) // I_PD after SnpToInvalid
      dut.io.snpDataResp.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.snpDataResp.bits.dataID.poke(1.U)
      dut.clock.step()
      dut.io.snpDataResp.valid.poke(false.B)
      dut.io.chiTXREQTask.valid.expect(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.copySnoopData.expect(true.B)
      dut.io.mshrTask.bits.writeBackId.expect(2.U)
      dut.clock.step() // copy accepted into RequestArb
      dut.io.nestedwb.valid.poke(true.B)
      dut.io.nestedwb.bits.set.poke(0.U)
      dut.io.nestedwb.bits.tag.poke(3.U)
      dut.io.nestedwb.bits.cSetDirty.poke(true.B)
      dut.io.nestedwbDataId.valid.expect(true.B)
      dut.io.nestedwbDataId.bits.expect(0.U)
      dut.clock.step() // MainPipe captured and copied the pool line
      dut.io.nestedwb.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)
      dut.io.chiTXREQTask.bits.chiOpcode.expect(DownstreamOpcode.CleanInvalid)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.opcode.expect(InternalOpcode.CleanInvalid)
      dut.clock.step()
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.free(0).poke(false.B)
      dut.io.msInfo(0).valid.expect(false.B)
    }
  }

  it should "reissue a request after RetryAck and matching PCrdGrant" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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

  it should "retain replay completion until delayed CompAck" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new MSHRCtl(c, ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 1, 0x22, hit = true)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.SC)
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

  it should "hold dirty victim until writeback completes" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.clock.step() // first WBF request handed to MainPipe
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.clock.step() // CopyBackWrData handed to MainPipe
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)
      // the re-armed refill replay fires; only its completion frees the entry
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.victimComplete.expect(true.B)
      dut.clock.step() // re-replay fires
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(false.B)
      dut.io.free(0).poke(false.B)
    }
  }

  it should "deallocate a failed WriteBackFull victim before denied replay" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // initial replay is accepted
      driveReplResp(dut, 0, CacheState.UD)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.clock.step() // WriteBackFull is sent

      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.respErr.poke(chi.RespErrEncodings.NDERR)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)

      // A's denied state must not turn B's victim data into an error response.
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.io.mshrTask.bits.denied.expect(false.B)
      dut.io.mshrTask.bits.corrupt.expect(false.B)
      dut.clock.step() // hand CopyBackWrData to MainPipe
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)

      // The old B mapping is cleaned by its own task before A is replayed.
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.invalidateVictim.expect(true.B)
      dut.io.mshrTask.bits.denied.expect(false.B)
      dut.io.mshrTask.bits.meta.state.expect(CacheState.UD.litValue)
      dut.clock.step()
      dut.io.victimInvalidateDone.valid.poke(true.B)
      dut.io.victimInvalidateDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimInvalidateDone.valid.poke(false.B)

      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.invalidateVictim.expect(false.B)
      dut.io.mshrTask.bits.denied.expect(true.B)
      dut.io.mshrTask.bits.meta.state.expect(CacheState.I.litValue)
      dut.io.mshrTask.bits.meta.client.expect(false.B)
    }
  }

  it should "hold failed victim while CopyBackWrData backpressured" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step()
      driveReplResp(dut, 0, CacheState.UD)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.respErr.poke(chi.RespErrEncodings.NDERR)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)

      dut.io.mshrTask.ready.poke(false.B)
      for (_ <- 0 until 3) {
        dut.io.mshrTask.valid.expect(true.B)
        dut.io.mshrTask.bits.sendVictimData.expect(true.B)
        dut.io.msInfo(0).valid.expect(true.B)
        dut.clock.step()
      }
      dut.io.mshrTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.invalidateVictim.expect(true.B)
    }
  }

  it should "not release a CMO before CompCMO is scheduled" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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

  it should "issue downstream CMO after nested Snoop ACK" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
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

  it should "accumulate CompData TraceTag independently" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.chiTXRSP.ready.poke(false.B)
      dut.io.mshrTask.ready.poke(false.B)
      dut.io.mshrAlloc_s3.bits.task.upstreamTraceTag.poke(false.B)
      dut.io.mshrAlloc_s3.bits.task.traceTag.poke(false.B)
      allocReadMiss(dut, 0, 0, 3)
      dut.io.chiRXDAT.valid.poke(true.B)
      dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.chiRXDAT.bits.txnID.poke(0.U)
      dut.io.chiRXDAT.bits.dbID.poke(7.U)
      dut.io.chiRXDAT.bits.homeNID.poke(8.U)
      dut.io.chiRXDAT.bits.traceTag.poke(true.B)
      dut.io.chiRXDAT.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.chiRXDAT.bits.traceTag.poke(false.B)
      dut.io.chiRXDAT.bits.dataID.poke(2.U)
      dut.clock.step()
      dut.io.chiRXDAT.valid.poke(false.B)
      for (_ <- 0 until 3) {
        dut.io.chiTXRSP.valid.expect(true.B)
        dut.io.chiTXRSP.bits.traceTag.expect(true.B)
        dut.io.chiTXRSP.bits.txnID.expect(7.U)
        dut.io.mshrTask.bits.upstreamTraceTag.expect(false.B)
        dut.clock.step()
      }
    }
  }

  it should "complete a separated response only after both halves arrive" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.upstreamTraceTag.poke(true.B)
      dut.io.mshrAlloc_s3.bits.task.traceTag.poke(true.B)
      dut.io.chiRXDAT.bits.traceTag.poke(true.B)
      dut.io.chiRXRSP.bits.traceTag.poke(false.B)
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
      dut.io.chiTXRSP.bits.traceTag.expect(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.upstreamTraceTag.expect(true.B)
    }
  }

  it should "route the CompAck from Comp for a MakeUnique miss" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
      dut.io.mshrTask.bits.refill.expect(true.B)
      dut.clock.step()
      driveReplResp(dut, 0, CacheState.I)
      dut.io.free(0).poke(true.B)
      dut.clock.step(2)
      dut.io.count.expect(0.U)
    }
  }

  it should "retain clean victim through stalled Comp branches" in {
    // CPL2 MSHR Comp drops copyback and requires CompAck; CompDBIDResp
    // authorizes clean CopyBackWrData and keeps ownership through its final beat.
    val rows = Seq((CacheState.SC, true, 1), (CacheState.UC, true, 2),
      (CacheState.SC, false, 1), (CacheState.UC, false, 2))
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    for ((state, compOnly, copybackResp) <- rows) {
      test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
        init(dut, p)
        allocReadMiss(dut, 0, 0, 99)
        feedBeats(dut, 0, 7, 5)
        dut.clock.step()
        dut.io.replResp.bits.tag.poke(17.U)
        dut.io.replResp.bits.way.poke(1.U)
        driveReplResp(dut, 0, state)
        dut.io.mshrTask.ready.poke(false.B)
        dut.io.victimDataReady.valid.poke(true.B)
        dut.io.victimDataReady.bits.poke(0.U)
        dut.clock.step()
        dut.io.victimDataReady.valid.poke(false.B)
        for (_ <- 0 until 4) {
          expectVictimRequest(dut, DownstreamOpcode.WriteEvictOrEvict)
          dut.io.mshrTask.bits.tag.expect(17.U)
          dut.io.mshrTask.bits.way.expect(1.U)
          dut.io.mshrTask.bits.expCompAck.expect(true.B)
          dut.io.mshrTask.bits.likelyShared.expect((state == CacheState.SC).B)
          dut.io.mshrTask.bits.memAttr.expect(13.U)
          dut.io.msInfo(0).valid.expect(true.B)
          dut.clock.step()
        }
        dut.io.mshrTask.ready.poke(true.B)
        dut.clock.step()
        dut.io.mshrTask.ready.poke(false.B)
        dut.clock.step(3)
        dut.io.mshrTask.valid.expect(false.B) // no CopyBackWrData before a DBID
        dut.io.msInfo(0).valid.expect(true.B)
        dut.io.chiTXRSP.ready.poke(false.B)
        dut.io.chiRXRSP.valid.poke(true.B)
        dut.io.chiRXRSP.bits.opcode.poke(if (compOnly) DownstreamResponseOpcode.Comp
          else DownstreamResponseOpcode.CompDBIDResp)
        dut.io.chiRXRSP.bits.txnID.poke(0.U)
        dut.io.chiRXRSP.bits.srcID.poke(9.U)
        dut.io.chiRXRSP.bits.dbID.poke(21.U)
        dut.io.chiRXRSP.bits.traceTag.poke(true.B)
        dut.clock.step()
        dut.io.chiRXRSP.valid.poke(false.B)
        dut.io.free(0).poke(true.B)
        for (_ <- 0 until 4) {
          dut.io.msInfo(0).valid.expect(true.B)
          if (compOnly) {
            dut.io.chiTXRSP.valid.expect(true.B)
            dut.io.chiTXRSP.bits.opcode.expect(DownstreamResponseOpcode.CompAck)
            dut.io.chiTXRSP.bits.tgtID.expect(9.U)
            dut.io.chiTXRSP.bits.txnID.expect(21.U)
            dut.io.chiTXRSP.bits.traceTag.expect(true.B)
            if (dut.io.mshrTask.valid.peek().litToBoolean)
              dut.io.mshrTask.bits.sendVictimData.expect(false.B)
          } else {
            dut.io.chiTXRSP.valid.expect(false.B)
            dut.io.mshrTask.valid.expect(true.B)
            dut.io.mshrTask.bits.sendVictimData.expect(true.B)
            dut.io.mshrTask.bits.resp.expect(copybackResp.U) // SC=1, UC=2; neither passes dirty
            dut.io.mshrTask.bits.tgtID.expect(9.U)
            dut.io.mshrTask.bits.txnID.expect(21.U)
            dut.io.mshrTask.bits.traceTag.expect(true.B)
          }
          dut.clock.step()
        }
        dut.io.mshrTask.ready.poke(true.B)
        if (compOnly) dut.io.chiTXRSP.ready.poke(true.B)
        dut.clock.step()
        if (!compOnly) {
          dut.io.msInfo(0).valid.expect(true.B)
          dut.io.victimDataDone.valid.poke(true.B)
          dut.io.victimDataDone.bits.poke(0.U)
          dut.clock.step()
          dut.io.victimDataDone.valid.poke(false.B)
        }
        dut.clock.step(2)
        dut.io.msInfo(0).valid.expect(false.B)
      }
    }
  }

  it should "ACK WriteEvictOrEvict Comp before freeing owner" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      allocReadMiss(dut, id = 0, set = 0, tag = 3)
      feedBeats(dut, 0, dbID = 7, homeNID = 5)
      dut.clock.step() // refill replay and read CompAck fire
      driveReplResp(dut, 0, CacheState.SC)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteEvictOrEvict)
      dut.clock.step()
      dut.io.chiTXRSP.ready.poke(false.B)
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(21.U)
      dut.io.chiRXRSP.bits.traceTag.poke(true.B)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.bits.sendVictimData.expect(false.B)
      dut.io.free(0).poke(true.B)
      for (_ <- 0 until 5) {
        dut.io.chiTXRSP.valid.expect(true.B)
        dut.io.chiTXRSP.bits.tgtID.expect(9.U)
        dut.io.chiTXRSP.bits.txnID.expect(21.U)
        dut.io.chiTXRSP.bits.traceTag.expect(true.B)
        dut.io.msInfo(0).valid.expect(true.B)
        dut.clock.step()
      }
      dut.io.chiTXRSP.ready.poke(true.B)
      dut.clock.step(2)
      dut.io.msInfo(0).valid.expect(false.B)
    }
  }

  it should "send clean CopyBackWrData on DBID branch" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      dut.io.mshrAlloc_s3.bits.task.upstreamTraceTag.poke(true.B)
      dut.io.mshrAlloc_s3.bits.task.traceTag.poke(true.B)
      allocReadMiss(dut, 0, 0, 3)
      feedBeats(dut, 0, 7, 5)
      dut.clock.step()
      driveReplResp(dut, 0, CacheState.SC)
      dut.io.victimDataReady.valid.poke(true.B)
      dut.io.victimDataReady.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataReady.valid.poke(false.B)
      expectVictimRequest(dut, DownstreamOpcode.WriteEvictOrEvict)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(0.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.io.mshrTask.bits.resp.expect(1.U)
      dut.io.mshrTask.bits.txnID.expect(12.U)
      dut.io.mshrTask.bits.traceTag.expect(false.B)
      dut.io.mshrTask.bits.upstreamTraceTag.expect(true.B)
      dut.io.chiTXRSP.valid.expect(false.B)
      dut.io.free(0).poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).valid.expect(true.B)
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(0.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)
      dut.clock.step(2)
      dut.io.msInfo(0).valid.expect(false.B)
    }
  }

  it should "propagate NDERR from Comp into the replay context" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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

  it should "fold invalid DAT parity into corruption bit" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      for ((badParity, poison) <- Seq((false, false), (true, false), (false, true))) {
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        init(dut, p)
        allocReadMiss(dut, id = 0, set = 0, tag = 3)
        dut.io.chiRXDAT.valid.poke(true.B)
        dut.io.chiRXDAT.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.chiRXDAT.bits.txnID.poke(0.U)
        dut.io.chiRXDAT.bits.resp.poke(0.U)
        dut.io.chiRXDAT.bits.respErr.poke(chi.RespErrEncodings.OK)
        for (beat <- 0 until 2) {
          val value = BigInt("1234", 16) + beat
          val check = ChiTestIntegrity.oddParity(value) ^ (if (badParity) BigInt(1) else BigInt(0))
          dut.io.chiRXDAT.bits.dataID.poke((beat * 2).U)
          dut.io.chiRXDAT.bits.data.poke(value.U)
          dut.io.chiRXDAT.bits.dataCheck.poke(check.U)
          dut.io.chiRXDAT.bits.poison.poke((if (poison) 1 else 0).U)
          dut.clock.step()
        }
        dut.io.chiRXDAT.valid.poke(false.B)
        dut.io.mshrTask.valid.expect(true.B)
        dut.io.mshrTask.bits.corrupt.expect((badParity || poison).B)
      }
    }
  }

  it should "invalidate the old alias with an alias-mismatch probe" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new MSHRCtl(c, ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 1, 0x22, hit = true)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.mshrAlloc_s3.bits.task.alias.poke(1.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.alias.poke(0.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.SC)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.mshrAlloc_s3.bits.task.alias.poke(0.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(false.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.alias.poke(0.U)
      // the mismatch is broadcast and the probe invalidates the old alias
      dut.io.msInfo(0).bits.aliasTask.expect(true.B)
      dut.io.cchiSnoopTask.valid.expect(true.B)
      dut.io.cchiSnoopTask.bits.chiOpcode.expect(CompactChiOpcode.Snp.SnpToInvalid)
      dut.io.cchiSnoopTask.bits.tagAlias.expect(0.U)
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

  it should "compare full alias and keep physical snoop address" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32,
      mshrCount = 2, aliasBits = 2)
    val c = CompactChiParams(tagAliasBits = 2)
    test(new AliasSnoopPath(c, ChiParams(), p)) { dut =>
      dut.io.sliceId.poke(0.U)
      dut.io.alloc.valid.poke(false.B)
      dut.io.snp.ready.poke(true.B)
      def alloc(alias: Int, metaAlias: Int): Unit = {
        dut.io.alloc.bits.task.set.poke(1.U)
        dut.io.alloc.bits.task.tag.poke(0x22.U)
        dut.io.alloc.bits.task.opcode.poke(InternalOpcode.ReadShared)
        dut.io.alloc.bits.task.alias.poke(alias.U)
        dut.io.alloc.bits.dirResult.set.poke(1.U)
        dut.io.alloc.bits.dirResult.way.poke(1.U)
        dut.io.alloc.bits.dirResult.tag.poke(0x22.U)
        dut.io.alloc.bits.dirResult.hit.poke(true.B)
        dut.io.alloc.bits.dirResult.meta.state.poke(CacheState.SC)
        dut.io.alloc.bits.dirResult.meta.client.poke(true.B)
        dut.io.alloc.bits.dirResult.meta.alias.poke(metaAlias.U)
        dut.io.alloc.valid.poke(true.B)
        dut.clock.step()
        dut.io.alloc.valid.poke(false.B)
      }
      // A same-alias ReadShared hit keeps the client ownership intact.
      alloc(alias = 2, metaAlias = 2)
      dut.io.msInfo(0).bits.aliasTask.expect(false.B)

      // tag 0x22, set 1, slice 0 give PA 0x4500 with PA[13:12] = 0. An alias
      // overlay at PA[12 +: 2] would corrupt the expected SNP address.
      val lineAddr = (BigInt(0x22) << 9) | (1 << 8)
      alloc(alias = 1, metaAlias = 2)
      dut.io.msInfo(1).bits.aliasTask.expect(true.B)
      dut.io.snp.valid.expect(true.B)
      dut.io.snp.bits.opcode.expect(CompactChiOpcode.Snp.SnpToInvalid)
      dut.io.snp.bits.tagAlias.expect(2.U)
      dut.io.snp.bits.addr.expect((lineAddr >> 3).U)
    }
  }

  it should "retain CleanShared client when Snoop data copied" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      init(dut, p)
      driveAlloc(dut, 0, 7, hit = true)
      dut.io.mshrAlloc_s3.bits.task.channel.poke(TaskChannel.Req)
      dut.io.mshrAlloc_s3.bits.task.opcode.poke(InternalOpcode.CleanShared)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.state.poke(CacheState.UC)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.client.poke(true.B)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.clientState.poke(2.U)
      dut.io.mshrAlloc_s3.bits.dirResult.meta.clientID.poke(3.U)
      dut.io.mshrAlloc_s3.valid.poke(true.B)
      dut.clock.step()
      dut.io.mshrAlloc_s3.valid.poke(false.B)
      dut.io.snpDataResp.valid.poke(true.B)
      dut.io.snpDataResp.bits.txnID.poke(0.U)
      dut.io.snpDataResp.bits.resp.poke(5.U) // SC + PassDirty, retains the client.
      for (beat <- 0 until 2) {
        dut.io.snpDataResp.bits.dataID.poke(beat.U)
        dut.clock.step()
      }
      dut.io.snpDataResp.valid.poke(false.B)
      dut.io.nestedwb.valid.poke(true.B)
      dut.io.nestedwb.bits.set.poke(0.U)
      dut.io.nestedwb.bits.tag.poke(7.U)
      dut.io.nestedwb.bits.cSetDirty.poke(true.B)
      dut.io.nestedwb.bits.cRetainClient.poke(true.B)
      dut.clock.step()
      dut.io.msInfo(0).bits.meta.client.expect(true.B)
      dut.io.msInfo(0).bits.meta.clientState.expect(1.U)
      dut.io.msInfo(0).bits.meta.clientID.expect(3.U)
      dut.io.nestedwb.bits.cRetainClient.poke(false.B) // A true invalidating ReleaseData still clears it.
      dut.clock.step()
      dut.io.msInfo(0).bits.meta.client.expect(false.B)
    }
  }

  it should "probe the client to Shared for CPL2 CleanShared nesting" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    val c = CompactChiParams(tagAliasBits = 1)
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
      dut.io.cchiSnoopTask.bits.chiOpcode.expect(CompactChiOpcode.Snp.SnpToShared)
    }
  }

  it should "progress mixed transactions independently" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 4)
    test(new MSHRCtl(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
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
      expectVictimRequest(dut, DownstreamOpcode.WriteBackFull)
      dut.io.mshrTask.bits.mshrId.expect(1.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(true.B)
      dut.io.chiRXRSP.bits.opcode.poke(DownstreamResponseOpcode.CompDBIDResp)
      dut.io.chiRXRSP.bits.txnID.poke(1.U)
      dut.io.chiRXRSP.bits.srcID.poke(9.U)
      dut.io.chiRXRSP.bits.dbID.poke(12.U)
      dut.clock.step()
      dut.io.chiRXRSP.valid.poke(false.B)
      dut.io.mshrTask.valid.expect(true.B)
      dut.io.mshrTask.bits.sendVictimData.expect(true.B)
      dut.io.mshrTask.bits.mshrId.expect(1.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(true.B)
      dut.io.victimDataDone.bits.poke(1.U)
      dut.clock.step()
      dut.io.victimDataDone.valid.poke(false.B)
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

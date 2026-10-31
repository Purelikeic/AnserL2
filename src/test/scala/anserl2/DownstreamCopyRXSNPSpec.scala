package anserl2

import anserl2.chi.{CHISNP, RXSNP}
import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/** Actual ingress, optionally connected to the unchanged RequestArb/MainPipe. */
class DownstreamRXSNPBoundaryHarness(consumer: Boolean = false) extends Module {
  private val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4, wbbReserved = 2)
  private val d = ChiParams()
  val io = IO(new Bundle {
    val snp = Flipped(Decoupled(new CHISNP(d)))
    // In the consumer harness, ready controls directory admission, while
    // accepted observes the real ingress-to-RequestArb handshake.
    val task = Decoupled(new TaskBundle(p))
    val accepted = Output(Bool())
    val conflict = Input(Bool())
    val wbbConflict = Input(Bool())
    val cmoConflict = Input(Bool())
    val nested = Input(Bool())
    val toClean = Input(Bool())
    val nestedPending = Output(Valid(UInt(p.mshrBits.W)))
    val queued = Output(UInt(2.W))
    val pipelineValid = Output(Bool())
    val response = Output(Valid(new TaskBundle(p)))
  })
  val ingress = Module(new RXSNP(d, p))
  ingress.io.rxsnp <> io.snp
  io.task.valid := ingress.io.task.valid
  io.task.bits := ingress.io.task.bits
  io.accepted := ingress.io.task.fire
  io.queued := ingress.io.queued
  io.nestedPending := ingress.io.nestedPending
  ingress.io.msInfo := 0.U.asTypeOf(ingress.io.msInfo)
  ingress.io.wbbInfo := 0.U.asTypeOf(ingress.io.wbbInfo)
  val tag = CacheAddress.tag("h4000".U(p.addrBits.W), p)
  val set = CacheAddress.set("h4000".U(p.addrBits.W), p)
  // Reference reqBlockSnpMask: a matching request receiving its first data
  // while blockRefill is set blocks the queued snoop.
  ingress.io.msInfo(0).valid := io.conflict
  ingress.io.msInfo(0).bits.tag := tag
  ingress.io.msInfo(0).bits.set := set
  ingress.io.msInfo(0).bits.wGrantFirst := true.B
  ingress.io.msInfo(0).bits.wCompFirst := true.B
  ingress.io.msInfo(0).bits.blockRefill := true.B
  ingress.io.wbbInfo(0).valid := io.wbbConflict
  ingress.io.wbbInfo(0).bits.tag := tag
  ingress.io.wbbInfo(0).bits.set := set
  // Independent victim owner; request tag differs from the snooped victim.
  val owner = ingress.io.msInfo(1)
  owner.valid := io.nested
  owner.bits.tag := tag + 1.U
  owner.bits.metaTag := tag
  owner.bits.set := set
  owner.bits.meta.state := CacheState.UD
  owner.bits.way := 1.U
  owner.bits.sCmoResp := true.B
  owner.bits.wReplResp := true.B
  owner.bits.wRprobeAckLast := true.B
  owner.bits.wRsnoopAckLast := true.B
  owner.bits.replaceData := true.B
  owner.bits.victimToClean := io.toClean
  // The adapter's CMO reservation guard deliberately also covers willFree.
  val cmo = ingress.io.msInfo(2)
  cmo.valid := io.cmoConflict
  cmo.bits.dirHit := true.B
  cmo.bits.meta.state := CacheState.SC
  cmo.bits.willFree := true.B

  if (consumer) {
    val arb = Module(new RequestArb(p))
    val pipe = Module(new MainPipe(p))
    arb.io.snpTask <> ingress.io.task
    arb.io.msInfo := ingress.io.msInfo
    arb.io.reqTask.valid := false.B
    arb.io.reqTask.bits := 0.U.asTypeOf(new TaskBundle(p))
    arb.io.evtTask.valid := false.B
    arb.io.evtTask.bits := 0.U.asTypeOf(new TaskBundle(p))
    arb.io.mshrTask.valid := false.B
    arb.io.mshrTask.bits := 0.U.asTypeOf(new TaskBundle(p))
    arb.io.fromMSHRCtl := 0.U.asTypeOf(new BlockInfo)
    arb.io.fromMainPipe := 0.U.asTypeOf(new BlockInfo)
    arb.io.fromUpTXRSP := false.B
    arb.io.fromUpTXDAT := false.B
    arb.io.fromDownTXREQ := false.B
    arb.io.fromDownTXRSP := false.B
    arb.io.fromDownTXDAT := false.B
    arb.io.fromDownDCT := false.B
    arb.io.fromUpResp := false.B
    arb.io.fromPrefetchResp := false.B
    arb.io.replayTxBlock := 0.U
    arb.io.dirRead_s1.ready := io.task.ready
    pipe.io.taskFromArb_s2 := arb.io.taskToPipe_s2
    pipe.io.dirResp_s3.valid := arb.io.taskToPipe_s2.valid
    pipe.io.dirResp_s3.bits := 0.U.asTypeOf(new DirResult(p))
    pipe.io.replResp_s3 := 0.U.asTypeOf(pipe.io.replResp_s3)
    pipe.io.refillBufResp_s3 := 0.U.asTypeOf(pipe.io.refillBufResp_s3)
    pipe.io.writeBackBufResp_s3 := 0.U.asTypeOf(pipe.io.writeBackBufResp_s3)
    pipe.io.dsRdata_s5 := 0.U.asTypeOf(new DSBlock(p))
    pipe.io.dsError_s5 := false.B
    pipe.io.mshrAllocPtr := 0.U
    pipe.io.sliceId := 0.U
    pipe.io.writeBackAllocId := p.mshrCount.U
    pipe.io.nestedwbDataValid := false.B
    pipe.io.cchiTXRSPTask.ready := true.B
    pipe.io.cchiTXDATTask.ready := true.B
    pipe.io.chiTXREQTask.ready := true.B
    pipe.io.chiTXRSPTask.ready := true.B
    pipe.io.chiTXDATTask.ready := true.B
    pipe.io.chiDCTTask.ready := true.B
    pipe.io.prefetchTrain.ready := true.B
    pipe.io.prefetchResp.ready := true.B
    io.pipelineValid := arb.io.taskToPipe_s2.valid
    io.response.valid := pipe.io.chiTXRSPTask.fire
    io.response.bits := pipe.io.chiTXRSPTask.bits
  } else {
    ingress.io.task.ready := io.task.ready
    io.pipelineValid := false.B
    io.response := 0.U.asTypeOf(io.response)
  }
}

/** Reference@101b795 RXSNP.scala:37-40,112-115: queue/handshake only. */
class ReferenceRXSNPHandshakeWitness extends Module {
  val io = IO(new Bundle {
    val rxsnp = Flipped(Decoupled(UInt(8.W)))
    val task = Decoupled(UInt(8.W))
    val stall = Input(Bool())
  })
  val rxsnp = Wire(io.rxsnp.cloneType)
  val queue = Module(new Queue(io.rxsnp.bits.cloneType, 2, flow = false))
  rxsnp <> queue.io.deq
  queue.io.enq <> io.rxsnp
  val stall = io.stall
  io.task.valid := rxsnp.valid && !stall
  io.task.bits := rxsnp.bits
  rxsnp.ready := io.task.ready && !stall
}

class DownstreamCopyRXSNPSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def init(dut: DownstreamRXSNPBoundaryHarness): Unit = {
    dut.io.conflict.poke(false.B)
    dut.io.wbbConflict.poke(false.B)
    dut.io.cmoConflict.poke(false.B)
    dut.io.nested.poke(false.B)
    dut.io.toClean.poke(false.B)
    dut.io.task.ready.poke(false.B)
    dut.io.snp.valid.poke(false.B)
  }

  private def enqueue(dut: DownstreamRXSNPBoundaryHarness, txn: Int = 37): Unit = {
    dut.io.snp.valid.poke(true.B)
    // SPEC: IHI0050E.b §13.10.17, Table 13-15: SnpShared = 0x01.
    dut.io.snp.bits.opcode.poke(0x01.U)
    dut.io.snp.bits.addr.poke((BigInt(0x4000) >> 3).U)
    dut.io.snp.bits.srcID.poke(8.U)
    dut.io.snp.bits.txnID.poke(txn.U)
    dut.io.snp.bits.fwdNID.poke(0.U)
    dut.io.snp.bits.fwdTxnID.poke(0.U)
    dut.io.snp.bits.retToSrc.poke(false.B)
    dut.io.snp.bits.traceTag.poke(false.B)
    dut.io.snp.bits.ns.poke(false.B)
    dut.io.snp.bits.doNotGoToSD.poke(false.B)
    dut.io.snp.ready.expect(true.B)
    dut.clock.step()
    dut.io.snp.valid.poke(false.B)
  }

  it should "withdraw an internal task on conflict while retaining its queued flit" in {
    // Revised task rule 4: only the internal task offer is revocable.
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      init(dut)
      enqueue(dut)
      dut.io.task.valid.expect(true.B)
      dut.clock.step()
      dut.io.conflict.poke(true.B)
      for (_ <- 0 until 3) {
        dut.io.task.valid.expect(false.B)
        dut.io.queued.expect(1.U)
        dut.io.accepted.expect(false.B)
        dut.clock.step()
      }
      dut.io.conflict.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.txnID.expect(37.U)
    }
  }

  it should "deliver one accepted snoop exactly once across a newly appearing conflict" in {
    // Reference queue accounting; SPEC: IHI0050E.b §14.2.1 covers acceptance
    // at the physical boundary, before the internal queued delivery tested here.
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      init(dut)
      enqueue(dut)
      dut.io.task.valid.expect(true.B)
      dut.clock.step()
      var deliveries = 0
      dut.io.conflict.poke(true.B)
      dut.io.task.ready.poke(true.B)
      if (dut.io.accepted.peek().litToBoolean) deliveries += 1
      dut.clock.step()
      dut.io.conflict.poke(false.B)
      for (_ <- 0 until 4) {
        if (dut.io.accepted.peek().litToBoolean) {
          dut.io.task.bits.txnID.expect(37.U)
          deliveries += 1
        }
        dut.clock.step()
      }
      dut.io.queued.expect(0.U)
      deliveries shouldBe 1
    }
  }

  it should "block a WBB conflict and deliver once after it clears" in {
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      init(dut)
      dut.io.wbbConflict.poke(true.B)
      enqueue(dut)
      dut.io.task.ready.poke(true.B)
      for (_ <- 0 until 3) {
        dut.io.task.valid.expect(false.B)
        dut.io.queued.expect(1.U)
        dut.clock.step()
      }
      dut.io.wbbConflict.poke(false.B)
      dut.io.accepted.expect(true.B)
      dut.io.task.bits.txnID.expect(37.U)
      dut.clock.step()
      dut.io.queued.expect(0.U)
      dut.io.task.valid.expect(false.B)
    }
  }

  it should "reserve a nested victim owner even while a WBB blocks delivery" in {
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      init(dut)
      dut.io.nested.poke(true.B)
      dut.io.wbbConflict.poke(true.B)
      enqueue(dut)
      for (_ <- 0 until 3) {
        dut.io.task.valid.expect(false.B)
        dut.io.nestedPending.valid.expect(true.B)
        dut.io.nestedPending.bits.expect(1.U)
        dut.clock.step()
      }
      dut.io.wbbConflict.poke(false.B)
      dut.io.task.ready.poke(true.B)
      dut.io.task.bits.snpHitRelease.expect(true.B)
      dut.io.task.bits.snpHitReleaseToInval.expect(true.B)
      dut.io.task.bits.snpHitReleaseWithData.expect(true.B)
      dut.io.task.bits.snpHitVictim.expect(true.B)
      dut.io.task.bits.snpHitVictimIdx.expect(1.U)
      dut.io.task.bits.way.expect(1.U)
      dut.clock.step()
      dut.io.nestedPending.valid.expect(false.B)
    }
  }

  it should "map a clean-release nested owner and its metadata without allocating state" in {
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      init(dut)
      dut.io.nested.poke(true.B)
      dut.io.toClean.poke(true.B)
      enqueue(dut)
      dut.io.nestedPending.valid.expect(true.B)
      dut.io.nestedPending.bits.expect(1.U)
      dut.io.task.bits.snpHitReleaseToClean.expect(true.B)
      dut.io.task.bits.snpHitReleaseToInval.expect(false.B)
      dut.io.task.bits.snpHitReleaseMeta.state.expect(3.U)
      dut.io.task.bits.snpHitVictimMeta.state.expect(3.U)
      dut.io.task.bits.snpHitVictimToClean.expect(true.B)
    }
  }

  it should "include the CMO victim reservation guard in extra blocking" in {
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      init(dut)
      dut.io.cmoConflict.poke(true.B)
      enqueue(dut)
      dut.io.task.ready.poke(true.B)
      dut.io.task.valid.expect(false.B)
      dut.clock.step(2)
      dut.io.queued.expect(1.U)
      dut.io.cmoConflict.poke(false.B)
      dut.io.accepted.expect(true.B)
      dut.clock.step()
      dut.io.queued.expect(0.U)
    }
  }

  it should "retain two back-to-back snoops in FIFO order through WBB blocking" in {
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      init(dut)
      dut.io.wbbConflict.poke(true.B)
      enqueue(dut, 37)
      enqueue(dut, 38)
      dut.io.queued.expect(2.U)
      dut.io.snp.ready.expect(false.B)
      dut.io.wbbConflict.poke(false.B)
      dut.io.task.ready.poke(true.B)
      for (txn <- Seq(37, 38)) {
        dut.io.accepted.expect(true.B)
        dut.io.task.bits.txnID.expect(txn.U)
        dut.clock.step()
      }
      dut.io.task.valid.expect(false.B)
      dut.io.queued.expect(0.U)
    }
  }

  it should "let unchanged RequestArb and MainPipe ignore a withdrawn offer and respond once" in {
    test(new DownstreamRXSNPBoundaryHarness(consumer = true)) { dut =>
      init(dut)
      dut.clock.step(10) // RequestArb directory reset finishes.
      enqueue(dut)
      dut.io.task.valid.expect(true.B)
      dut.io.accepted.expect(false.B)
      dut.clock.step()
      dut.io.conflict.poke(true.B)
      dut.io.task.ready.poke(true.B)
      for (_ <- 0 until 4) {
        dut.io.task.valid.expect(false.B)
        dut.io.accepted.expect(false.B)
        dut.io.pipelineValid.expect(false.B)
        dut.io.response.valid.expect(false.B)
        dut.clock.step()
      }
      dut.io.conflict.poke(false.B)
      var accepted = 0
      var responses = 0
      for (_ <- 0 until 12) {
        if (dut.io.accepted.peek().litToBoolean) accepted += 1
        if (dut.io.response.valid.peek().litToBoolean) {
          dut.io.response.bits.txnID.expect(37.U)
          // SPEC: IHI0050E.b §13.10.17, Table 13-14: SnpResp = 0x01.
          dut.io.response.bits.chiOpcode.expect(0x01.U)
          responses += 1
        }
        dut.clock.step()
      }
      accepted shouldBe 1
      responses shouldBe 1
      dut.io.queued.expect(0.U)
    }
  }

  it should "demonstrate reference valid withdrawal when stall rises before handshake" in {
    test(new ReferenceRXSNPHandshakeWitness) { dut =>
      dut.io.rxsnp.valid.poke(true.B)
      dut.io.rxsnp.bits.poke(37.U)
      dut.io.task.ready.poke(false.B)
      dut.io.stall.poke(false.B)
      dut.clock.step()
      dut.io.rxsnp.valid.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.clock.step()
      dut.io.stall.poke(true.B)
      dut.io.task.valid.expect(false.B)
      dut.clock.step()
      dut.io.stall.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.expect(37.U)
    }
  }
}

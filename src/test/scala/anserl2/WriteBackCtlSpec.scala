package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import circt.stage.ChiselStage
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class WriteBackCtlSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val c = CompactChiParams(tagAliasBits = 1)
  private val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32,
    mshrCount = 2, wbbReserved = 2)

  it should "reject a receive pool without reserved writeback entries" in {
    val error = intercept[IllegalArgumentException] {
      ChiselStage.emitCHIRRTL(new WriteBackCtl(c, p.copy(wbbReserved = 0)))
    }
    error.getMessage should include ("at least one reserved writeback entry")
  }

  private def init(dut: WriteBackCtl): Unit = {
    dut.io.alloc.valid.poke(false.B)
    dut.io.snoopIn.valid.poke(false.B)
    dut.io.snoopOut.ready.poke(true.B)
    dut.io.snoopResp.valid.poke(false.B)
    dut.io.snoopDataDone.valid.poke(false.B)
    dut.io.dataResp.valid.poke(false.B)
    dut.io.drainDone.valid.poke(false.B)
    dut.io.drainTask.ready.poke(false.B)
    dut.io.inflightWbf.poke(0.U)
    dut.io.wbfPending.poke(false.B)
  }
  private def allocWbf(dut: WriteBackCtl, txn: Int, expectedId: Int): Unit = {
    dut.io.alloc.valid.poke(true.B)
    dut.io.alloc.bits.opcode.poke(InternalOpcode.WriteBackFull)
    dut.io.alloc.bits.srcID.poke(3.U)
    dut.io.alloc.bits.txnID.poke(txn.U)
    dut.io.allocId.expect(expectedId.U)
    dut.clock.step()
    dut.io.alloc.valid.poke(false.B)
  }
  private def sendData(dut: WriteBackCtl, id: Int, snoop: Boolean): Unit = {
    dut.io.dataResp.valid.poke(true.B)
    dut.io.dataResp.bits.opcode.poke(if (snoop) CompactChiOpcode.Dat.SnpRespData
      else CompactChiOpcode.Dat.CopyBackWrData)
    dut.io.dataResp.bits.srcID.poke((if (snoop) 0 else 3).U)
    dut.io.dataResp.bits.txnID.poke(id.U)
    for (beat <- 0 until 2) {
      dut.io.dataResp.bits.dataID.poke(beat.U)
      dut.io.dataResp.bits.data.poke((0x1111 + beat).U)
      dut.io.writeBack.valid.expect(true.B)
      dut.io.writeBack.bits.id.expect(id.U)
      dut.io.writeBack.bits.beatMask.expect((1 << beat).U)
      dut.clock.step()
    }
    dut.io.dataResp.valid.poke(false.B)
  }
  it should "retain non-ECC write errors until the drain and clear them on pool reuse" in {
    test(new WriteBackCtl(c, p)) { dut =>
      init(dut)
      for (error <- Seq(3, 2, 0)) {
        allocWbf(dut, 7, 2)
        dut.io.dataResp.bits.respErr.poke(error.U)
        sendData(dut, 2, snoop = false)
        for (_ <- 0 until 5) {
          dut.io.drainTask.valid.expect(true.B)
          dut.io.drainTask.bits.denied.expect((error == 3).B)
          dut.io.drainTask.bits.corrupt.expect((error == 2 || error == 3).B)
          dut.io.freeCount.expect(1.U)
          dut.clock.step()
        }
        dut.io.drainTask.ready.poke(true.B)
        dut.clock.step()
        dut.io.drainTask.ready.poke(false.B)
        dut.io.drainDone.valid.poke(true.B)
        dut.io.drainDone.bits.poke(2.U)
        dut.clock.step()
        dut.io.drainDone.valid.poke(false.B)
        dut.io.freeCount.expect(2.U)
      }
    }
  }

  it should "retain a data TraceTag through drain backpressure and clear it on reuse" in {
    test(new WriteBackCtl(c, p)) { dut =>
      init(dut)
      for (tagged <- Seq(true, false)) {
        dut.io.alloc.bits.traceTag.poke(false.B)
        dut.io.alloc.bits.upstreamTraceTag.poke(false.B)
        allocWbf(dut, 7, 2)
        dut.io.dataResp.valid.poke(true.B)
        dut.io.dataResp.bits.opcode.poke(CompactChiOpcode.Dat.CopyBackWrData)
        dut.io.dataResp.bits.srcID.poke(3.U)
        dut.io.dataResp.bits.txnID.poke(2.U)
        for (beat <- 0 until 2) {
          dut.io.dataResp.bits.dataID.poke(beat.U)
          dut.io.dataResp.bits.traceTag.poke((tagged && beat == 0).B)
          dut.clock.step()
        }
        dut.io.dataResp.valid.poke(false.B)
        for (_ <- 0 until 4) {
          dut.io.drainTask.valid.expect(true.B)
          dut.io.drainTask.bits.traceTag.expect(tagged.B)
          dut.io.drainTask.bits.upstreamTraceTag.expect(tagged.B)
          dut.clock.step()
        }
        dut.io.drainTask.ready.poke(true.B)
        dut.clock.step()
        dut.io.drainTask.ready.poke(false.B)
        dut.io.drainDone.valid.poke(true.B)
        dut.io.drainDone.bits.poke(2.U)
        dut.clock.step()
        dut.io.drainDone.valid.poke(false.B)
      }
    }
  }

  it should "reserve an absolute WBF DBID until its completed drain" in {
    test(new WriteBackCtl(c, p)) { dut =>
      init(dut)
      allocWbf(dut, 7, 2)
      dut.io.freeCount.expect(1.U)
      sendData(dut, 2, snoop = false)
      dut.io.drainTask.valid.expect(true.B)
      dut.io.drainTask.bits.writeBackId.expect(2.U)
      dut.clock.step(4)
      dut.io.drainTask.bits.writeBackId.expect(2.U)
      dut.io.drainTask.ready.poke(true.B)
      dut.clock.step()
      dut.io.freeCount.expect(1.U)
      dut.io.drainDone.valid.poke(true.B)
      dut.io.drainDone.bits.poke(2.U)
      dut.io.freeCount.expect(2.U) // Same-cycle reuse is legal, but the old reservation is still live.
      dut.io.occupancy.expect(1.U)
      dut.clock.step()
      dut.io.drainDone.valid.poke(false.B)
      dut.io.freeCount.expect(2.U)
      dut.io.occupancy.expect(0.U)
    }
  }
  it should "reuse every pool slot with allocation winning over release" in {
    test(new WriteBackCtl(c, p)) { dut =>
      init(dut)
      allocWbf(dut, 7, 2)
      allocWbf(dut, 8, 3)
      dut.io.freeCount.expect(0.U)
      for (id <- Seq(3, 2)) {
        sendData(dut, id, snoop = false)
        dut.io.drainTask.ready.poke(true.B)
        dut.io.drainTask.bits.writeBackId.expect(id.U)
        dut.clock.step()
        dut.io.drainTask.ready.poke(false.B)
        dut.io.drainDone.valid.poke(true.B)
        dut.io.drainDone.bits.poke(id.U)
        dut.io.alloc.valid.poke(true.B)
        dut.io.alloc.bits.opcode.poke(InternalOpcode.WriteBackFull)
        dut.io.alloc.bits.srcID.poke(3.U)
        dut.io.alloc.bits.txnID.poke((id + 10).U)
        dut.io.allocId.expect(id.U)
        dut.clock.step()
        dut.io.drainDone.valid.poke(false.B)
        dut.io.alloc.valid.poke(false.B)
        dut.io.freeCount.expect(0.U)
        dut.io.drainTask.valid.expect(false.B)
      }
    }
  }
  it should "keep Snoop data reserved until MainPipe captures it" in {
    test(new WriteBackCtl(c, p)) { dut =>
      init(dut)
      dut.io.snoopIn.valid.poke(true.B)
      dut.io.snoopIn.bits.snoopTxnID.poke(1.U)
      dut.io.snoopIn.bits.targetID.poke(0.U)
      dut.io.snoopIn.bits.chiOpcode.poke(CompactChiOpcode.Snp.SnpToInvalid)
      dut.io.snoopIn.bits.address.poke("h100".U)
      dut.io.snoopAlloc.valid.expect(true.B)
      dut.io.snoopAlloc.bits.owner.expect(1.U)
      dut.io.snoopAlloc.bits.dataId.expect(2.U)
      dut.clock.step()
      dut.io.snoopIn.valid.poke(false.B)
      dut.io.snoopOut.bits.snoopTxnID.expect(2.U)
      dut.clock.step()
      sendData(dut, 2, snoop = true)
      dut.io.info.foreach(_.valid.expect(false.B)) // WBF-only info omits this Snoop reservation.
      dut.io.occupancy.expect(1.U)
      dut.io.freeCount.expect(1.U)
      dut.io.drainTask.valid.expect(false.B)
      dut.clock.step(4)
      dut.io.freeCount.expect(1.U)
      dut.io.snoopDataDone.valid.poke(true.B)
      dut.io.snoopDataDone.bits.poke(2.U)
      allocWbf(dut, 7, 2)
      dut.io.snoopDataDone.valid.poke(false.B)
      dut.io.freeCount.expect(1.U)
      sendData(dut, 2, snoop = false)
      dut.io.drainTask.valid.expect(true.B)
    }
  }
  it should "allocate unique IDs to simultaneous Snoop and WBF contexts" in {
    test(new WriteBackCtl(c, p)) { dut =>
      init(dut)
      dut.io.snoopIn.valid.poke(true.B)
      dut.io.snoopIn.bits.snoopTxnID.poke(1.U)
      dut.io.snoopIn.bits.targetID.poke(0.U)
      dut.io.alloc.valid.poke(true.B)
      dut.io.alloc.bits.opcode.poke(InternalOpcode.WriteBackFull)
      dut.io.alloc.bits.srcID.poke(3.U)
      dut.io.snoopAlloc.bits.dataId.expect(2.U)
      dut.io.allocId.expect(3.U)
      dut.clock.step()
      dut.io.alloc.valid.poke(false.B)
      dut.io.snoopIn.valid.poke(false.B)
      dut.io.freeCount.expect(0.U)
      dut.io.snoopResp.valid.poke(true.B)
      dut.io.snoopResp.bits.txnID.poke(2.U)
      dut.io.snoopResp.bits.srcID.poke(0.U)
      dut.io.snoopResp.bits.traceTag.poke(true.B)
      dut.io.snoopRespToMSHR.valid.expect(true.B)
      dut.io.snoopRespToMSHR.bits.txnID.expect(1.U)
      dut.io.snoopRespToMSHR.bits.traceTag.expect(true.B)
      dut.clock.step()
      dut.io.snoopResp.valid.poke(false.B)
      dut.io.freeCount.expect(1.U)
      dut.io.info(1).valid.expect(true.B)
    }
  }
  it should "reserve headroom for accepted and waiting WBF tasks" in {
    test(new WriteBackCtl(c, p)) { dut =>
      init(dut)
      dut.io.snoopIn.valid.poke(true.B)
      dut.io.inflightWbf.poke(1.U)
      dut.io.wbfPending.poke(true.B)
      dut.io.snoopIn.ready.expect(false.B)
      dut.io.wbfPending.poke(false.B)
      dut.io.snoopIn.ready.expect(true.B)
    }
  }
}

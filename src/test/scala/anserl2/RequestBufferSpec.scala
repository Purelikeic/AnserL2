package anserl2

import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class RequestBufferSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def init(dut: RequestBuffer, p: CacheParams): Unit = {
    dut.io.in.valid.poke(false.B)
    dut.io.out.ready.poke(true.B)
    dut.io.mainPipeBlock(0).poke(false.B)
    dut.io.mainPipeBlock(1).poke(false.B)
    dut.io.taskFromArb_s2.valid.poke(false.B)
    dut.io.pendingPrefetchLine.valid.poke(false.B)
    dut.io.s1Entrance.valid.poke(false.B)
    dut.io.prefetchLookup.address.poke(0.U)
    dut.io.prefetchLookup.unique.poke(false.B)
    dut.io.mayCancelHint.poke(false.B)
    for (i <- 0 until p.mshrCount) {
      dut.io.mshrInfo(i).valid.poke(false.B)
      dut.io.mshrInfo(i).bits.willFree.poke(false.B)
      dut.io.mshrInfo(i).bits.isPrefetch.poke(false.B)
      dut.io.mshrInfo(i).bits.blockRefill.poke(false.B)
      dut.io.mshrInfo(i).bits.prefetchMerge.poke(false.B)
      dut.io.mshrInfo(i).bits.set.poke(0.U)
      dut.io.mshrInfo(i).bits.tag.poke(0.U)
    }
  }

  private def driveRead(dut: RequestBuffer, p: CacheParams): Unit = {
    dut.io.in.bits.opcode.poke(InternalOpcode.ReadShared)
    dut.io.in.bits.channel.poke(TaskChannel.Req)
    dut.io.in.bits.set.poke(1.U)
    dut.io.in.bits.tag.poke("h123".U)
    dut.io.in.bits.wayMask.poke(((1 << p.ways) - 1).U(p.ways.W))
  }

  for ((opcode, granted) <- Seq((InternalOpcode.ReadUnique, false),
    (InternalOpcode.MakeUnique, false), (InternalOpcode.ReadShared, true))) {
    it should s"buffer an incompatible or late prefetch merge ${opcode.litValue}/$granted" in {
      val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
      test(new RequestBuffer(p)) { dut =>
        init(dut, p)
        driveRead(dut, p)
        dut.io.in.bits.opcode.poke(opcode)
        dut.io.in.bits.txnID.poke(77.U)
        dut.io.in.valid.poke(true.B)
        dut.io.mshrInfo(0).valid.poke(true.B)
        dut.io.mshrInfo(0).bits.isPrefetch.poke(true.B)
        dut.io.mshrInfo(0).bits.prefetchMergeClosed.poke(granted.B)
        dut.io.mshrInfo(0).bits.set.poke(1.U)
        dut.io.mshrInfo(0).bits.tag.poke("h123".U)
        dut.io.aMergeTask.valid.expect(false.B)
        dut.io.out.valid.expect(false.B)
        dut.clock.step()
        dut.io.in.valid.poke(false.B)
        dut.clock.step(3)
        dut.io.mshrInfo(0).valid.poke(false.B)
        dut.clock.step()
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.txnID.expect(77.U)
        dut.clock.step()
        dut.io.out.valid.expect(false.B)
      }
    }
  }

  it should "retain a duplicate local prefetch that already owns terminal feedback" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
    test(new RequestBuffer(p)) { dut =>
      init(dut, p)
      driveRead(dut, p)
      dut.io.in.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.in.bits.fromL2pft.poke(true.B)
      dut.io.in.bits.pftResp.poke(true.B)
      dut.io.in.bits.prefetchSource.poke(prefetch.PrefetchSource.PBOP.U)
      dut.io.in.bits.prefetchAddress.poke(0x1040.U)
      dut.io.mshrInfo(0).valid.poke(true.B)
      dut.io.mshrInfo(0).bits.isPrefetch.poke(true.B)
      dut.io.mshrInfo(0).bits.set.poke(1.U)
      dut.io.mshrInfo(0).bits.tag.poke("h123".U)
      dut.io.in.valid.poke(true.B)
      dut.io.in.ready.expect(true.B)
      dut.io.out.valid.expect(false.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.occupancy.expect(1.U)
      dut.clock.step(3)
      dut.io.mshrInfo(0).valid.poke(false.B)
      dut.clock.step()
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.pftResp.expect(true.B)
      dut.io.out.bits.prefetchAddress.expect(0x1040.U)
    }
  }

  it should "consume a covered hint at full capacity without replacing a pending transfer" in {
    val params = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
    val line = BigInt(0x1040)
    test(new RequestBuffer(params, entries = 1)) { dut =>
      init(dut, params)
      driveRead(dut, params)
      dut.io.in.bits.set.poke(params.setOf(line).U)
      dut.io.in.bits.tag.poke(params.tagOf(line).U)
      dut.io.in.bits.txnID.poke(77.U)
      dut.io.in.valid.poke(true.B)
      dut.io.out.ready.poke(false.B)
      dut.clock.step()
      dut.io.occupancy.expect(1.U)
      dut.io.prefetchLookup.address.poke(line.U)
      dut.io.in.bits.txnID.poke(99.U)
      dut.io.in.bits.fromL2pft.poke(true.B)
      dut.io.in.bits.pftResp.poke(true.B)
      dut.io.in.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.in.ready.expect(false.B)
      dut.io.canceledHint.expect(false.B)
      dut.io.mayCancelHint.poke(true.B)
      dut.io.prefetchLookup.unique.poke(true.B)
      dut.io.in.bits.opcode.poke(InternalOpcode.StashUnique)
      dut.io.in.ready.expect(false.B)
      dut.io.canceledHint.expect(false.B)
      dut.io.prefetchLookup.unique.poke(false.B)
      dut.io.in.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.out.ready.poke(true.B)
      dut.io.in.ready.expect(true.B)
      dut.io.canceledHint.expect(true.B)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.txnID.expect(77.U)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.empty.expect(true.B)
      dut.io.out.valid.expect(false.B)
      dut.io.canceledHint.expect(false.B)
    }
  }

  it should "queue a prefetch behind the in-pipe line and let another set issue" in {
    val params = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
    test(new RequestBuffer(params)) { dut =>
      init(dut, params)
      driveRead(dut, params)
      dut.io.in.valid.poke(true.B)
      dut.io.in.bits.fromL2pft.poke(true.B)
      dut.io.in.bits.pftResp.poke(true.B)
      dut.io.in.bits.opcode.poke(InternalOpcode.StashShared)
      dut.io.in.bits.txnID.poke(24.U)
      dut.io.pendingPrefetchLine.valid.poke(true.B)
      dut.io.pendingPrefetchLine.bits.poke(((BigInt(0x123) << params.setBits) | 1).U)
      dut.io.out.valid.expect(false.B)
      dut.io.in.bits.fromL2pft.poke(false.B)
      dut.io.out.valid.expect(true.B)
      dut.io.in.bits.fromL2pft.poke(true.B)
      dut.io.pendingPrefetchLine.valid.poke(false.B)
      dut.io.taskFromArb_s2.valid.poke(true.B)
      dut.io.taskFromArb_s2.bits.channel.poke(TaskChannel.Req)
      dut.io.taskFromArb_s2.bits.fromL2pft.poke(true.B)
      dut.io.taskFromArb_s2.bits.mshrTask.poke(false.B)
      dut.io.taskFromArb_s2.bits.set.poke(1.U)
      dut.io.taskFromArb_s2.bits.tag.poke("h124".U)
      dut.io.out.valid.expect(true.B)
      dut.io.taskFromArb_s2.bits.tag.poke("h123".U)
      dut.io.in.ready.expect(true.B)
      dut.io.out.valid.expect(false.B)
      dut.clock.step()
      dut.io.taskFromArb_s2.valid.poke(false.B)
      dut.io.mshrInfo(0).valid.poke(true.B)
      dut.io.mshrInfo(0).bits.set.poke(1.U)
      dut.io.mshrInfo(0).bits.tag.poke("h123".U)
      dut.io.mshrInfo(0).bits.isPrefetch.poke(true.B)
      dut.io.in.bits.set.poke(2.U)
      dut.io.in.bits.txnID.poke(25.U)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.txnID.expect(25.U)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.clock.step(3)
      dut.io.out.valid.expect(false.B)
      dut.io.mshrInfo(0).valid.poke(false.B)
      dut.clock.step()
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.txnID.expect(24.U)
      dut.io.out.bits.pftResp.expect(true.B)
      dut.clock.step()
      dut.io.empty.expect(true.B)
    }
  }

  it should "find only a queued stash with the same line and permission" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
    val line = BigInt(0x1000)
    test(new RequestBuffer(p)) { dut =>
      init(dut, p)
      driveRead(dut, p)
      dut.io.mainPipeBlock(0).poke(true.B)
      dut.io.in.bits.opcode.poke(InternalOpcode.StashUnique)
      dut.io.in.bits.fromL2pft.poke(true.B)
      dut.io.in.bits.pftResp.poke(true.B)
      dut.io.in.bits.set.poke(p.setOf(line).U)
      dut.io.in.bits.tag.poke(p.tagOf(line).U)
      dut.io.prefetchLookup.address.poke((line + 32).U)
      dut.io.prefetchLookup.unique.poke(true.B)
      dut.io.queuedPrefetchHit.expect(false.B)
      dut.io.in.valid.poke(true.B)
      dut.io.in.ready.expect(true.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.queuedPrefetchHit.expect(true.B)
      dut.io.prefetchLookup.unique.poke(false.B)
      dut.io.queuedPrefetchHit.expect(false.B)
      dut.io.prefetchLookup.address.poke((line + 256).U)
      dut.io.prefetchLookup.unique.poke(true.B)
      dut.io.queuedPrefetchHit.expect(false.B)
      dut.io.prefetchLookup.address.poke(line.U)
      dut.io.mainPipeBlock(0).poke(false.B)
      dut.clock.step()
      dut.io.out.valid.expect(true.B)
      dut.io.queuedPrefetchHit.expect(true.B)
      dut.clock.step()
      dut.io.empty.expect(true.B)
      dut.io.queuedPrefetchHit.expect(false.B)
    }
  }

  it should "suppress a speculative stash only when the queued demand covers its line and permission" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
    val line = BigInt(0x1000)
    test(new RequestBuffer(p)) { dut =>
      init(dut, p)
      driveRead(dut, p)
      dut.io.mainPipeBlock(0).poke(true.B)
      dut.io.in.bits.set.poke(p.setOf(line).U)
      dut.io.in.bits.tag.poke(p.tagOf(line).U)
      dut.io.in.valid.poke(true.B)
      dut.io.in.ready.expect(true.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.prefetchLookup.address.poke(line.U)
      dut.io.prefetchLookup.unique.poke(false.B)
      dut.io.queuedPrefetchHit.expect(true.B)
      dut.io.prefetchLookup.unique.poke(true.B)
      dut.io.queuedPrefetchHit.expect(false.B)
      dut.io.in.bits.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.in.bits.expCompData.poke(true.B)
      dut.io.in.bits.set.poke(p.setOf(line + 256).U)
      dut.io.in.bits.tag.poke(p.tagOf(line + 256).U)
      dut.io.in.bits.txnID.poke(2.U)
      dut.io.in.valid.poke(true.B)
      dut.io.in.ready.expect(true.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.queuedPrefetchHit.expect(false.B)
      dut.io.prefetchLookup.address.poke((line + 256).U)
      dut.io.queuedPrefetchHit.expect(true.B)
      dut.io.prefetchLookup.unique.poke(false.B)
      dut.io.queuedPrefetchHit.expect(true.B)
      dut.io.in.bits.expCompData.poke(false.B)
      dut.io.in.bits.tag.poke(p.tagOf(line + 512).U)
      dut.io.in.bits.set.poke(p.setOf(line + 512).U)
      dut.io.in.bits.txnID.poke(3.U)
      dut.io.in.valid.poke(true.B)
      dut.io.in.ready.expect(true.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.prefetchLookup.address.poke((line + 512).U)
      dut.io.queuedPrefetchHit.expect(false.B)
      dut.io.mainPipeBlock(0).poke(false.B)
      dut.clock.step(4)
      dut.io.empty.expect(true.B)
      dut.io.prefetchLookup.address.poke(line.U)
      dut.io.queuedPrefetchHit.expect(false.B)
    }
  }

  it should "flow a conflict-free request directly when the output is ready" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new RequestBuffer(p)) { dut =>
      init(dut, p)
      driveRead(dut, p)
      dut.io.in.valid.poke(true.B)
      dut.io.out.valid.expect(true.B)
      dut.io.in.ready.expect(true.B)
      dut.io.out.bits.opcode.expect(InternalOpcode.ReadShared)
      dut.io.out.valid.expect(true.B)
      dut.io.out.ready.expect(true.B)
    }
  }

  it should "buffer a request when the downstream is not ready" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new RequestBuffer(p)) { dut =>
      init(dut, p)
      driveRead(dut, p)
      dut.io.in.valid.poke(true.B)
      dut.io.out.ready.poke(false.B)
      dut.io.in.ready.expect(true.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      for (_ <- 0 until 8) {
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.tag.expect("h123".U)
        dut.clock.step()
      }
      dut.io.out.ready.poke(true.B)
      dut.io.out.valid.expect(true.B)
      dut.clock.step()
      dut.io.out.valid.expect(false.B)
    }
  }

  it should "fill free entries while a selected request is stalled" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
    test(new RequestBuffer(p, entries = 2)) { dut =>
      init(dut, p)
      driveRead(dut, p)
      dut.io.out.ready.poke(false.B)
      dut.io.in.valid.poke(true.B)
      dut.io.in.bits.txnID.poke(1.U)
      dut.clock.step()
      dut.io.in.bits.set.poke(0.U)
      dut.io.in.bits.txnID.poke(2.U)
      dut.io.in.ready.expect(true.B)
      dut.io.out.bits.txnID.expect(1.U)
      dut.clock.step()
      dut.io.occupancy.expect(2.U)
      dut.io.in.ready.expect(false.B)
      dut.io.in.valid.poke(false.B)
      dut.io.out.ready.poke(true.B)
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.txnID.expect(1.U)
      dut.clock.step()
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.txnID.expect(2.U)
      dut.clock.step()
      dut.io.empty.expect(true.B)
    }
  }

  for (sameSet <- Seq(false, true)) {
    it should s"replace a consumed selection only with a different set (sameSet=$sameSet)" in {
      val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
      test(new RequestBuffer(p, entries = 2)) { dut =>
        init(dut, p)
        driveRead(dut, p)
        dut.io.out.ready.poke(false.B)
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.txnID.poke(1.U)
        dut.clock.step()
        dut.io.in.bits.set.poke((if (sameSet) 1 else 2).U)
        dut.io.in.bits.tag.poke(0x234.U)
        dut.io.in.bits.txnID.poke(2.U)
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
        dut.io.in.valid.poke(false.B)
        dut.io.occupancy.expect(2.U)
        for (_ <- 0 until 2) {
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.txnID.expect(1.U)
          dut.clock.step()
        }
        dut.io.out.ready.poke(true.B)
        dut.clock.step()
        dut.io.occupancy.expect(1.U)
        if (sameSet) {
          dut.io.out.valid.expect(false.B)
          dut.clock.step()
        }
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.txnID.expect(2.U)
        dut.clock.step()
        dut.io.empty.expect(true.B)
      }
    }
  }

  for (fullSet <- Seq(true, false)) {
    val conflict = if (fullSet) "all ways reserved" else "same set entering s1"
    it should s"select a ready entry ahead of one blocked by $conflict" in {
      val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
      test(new RequestBuffer(p)) { dut =>
        init(dut, p)
        driveRead(dut, p)
        dut.io.mainPipeBlock(0).poke(true.B)
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.txnID.poke(1.U)
        dut.clock.step()
        dut.io.in.bits.set.poke(2.U)
        dut.io.in.bits.txnID.poke(2.U)
        dut.clock.step()
        dut.io.in.valid.poke(false.B)
        dut.io.occupancy.expect(2.U)

        if (fullSet) {
          for (i <- 0 until p.mshrCount) {
            dut.io.mshrInfo(i).valid.poke(true.B)
            dut.io.mshrInfo(i).bits.set.poke(1.U)
            dut.io.mshrInfo(i).bits.tag.poke(i.U)
          }
        } else {
          dut.io.s1Entrance.valid.poke(true.B)
          dut.io.s1Entrance.bits.set.poke(1.U)
        }
        dut.io.mainPipeBlock(0).poke(false.B)
        dut.clock.step()
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.txnID.expect(2.U)
        dut.clock.step()
        dut.io.occupancy.expect(1.U)

        dut.io.s1Entrance.valid.poke(false.B)
        dut.io.mshrInfo(0).valid.poke(false.B)
        dut.clock.step()
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.txnID.expect(1.U)
        dut.clock.step()
        dut.io.empty.expect(true.B)
      }
    }
  }

  for (offered <- Seq(false, true)) {
    it should s"recheck a selected request without withdrawing an offer (offered=$offered)" in {
      val p = CacheParams(capacityBytes = 2048, ways = 2, mshrCount = 2)
      test(new RequestBuffer(p, entries = 2)) { dut =>
        init(dut, p)
        driveRead(dut, p)
        dut.io.out.ready.poke(false.B)
        dut.io.mainPipeBlock(0).poke(true.B)
        dut.io.in.valid.poke(true.B)
        dut.io.in.bits.txnID.poke(1.U)
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
        dut.io.in.bits.set.poke(2.U)
        dut.io.in.bits.txnID.poke(2.U)
        dut.io.in.ready.expect(true.B)
        dut.clock.step()
        dut.io.in.valid.poke(false.B)
        dut.io.mainPipeBlock(0).poke(false.B)
        dut.clock.step() // Select entry 1 from the queue.
        if (offered) {
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.txnID.expect(1.U)
          dut.clock.step() // The first stalled offer now commits the output.
        }
        dut.io.mshrInfo(0).valid.poke(true.B)
        dut.io.mshrInfo(0).bits.set.poke(1.U)
        dut.io.mshrInfo(0).bits.tag.poke(0x123.U)
        dut.io.occupancy.expect(2.U)

        if (offered) {
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.txnID.expect(1.U)
          dut.clock.step(2)
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.txnID.expect(1.U)
          dut.io.mshrInfo(0).valid.poke(false.B)
        } else {
          dut.io.out.valid.expect(false.B)
          dut.clock.step() // Reselect entry 2, leaving entry 1 in the queue.
          dut.io.occupancy.expect(2.U)
        }
        dut.io.out.ready.poke(true.B)
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.txnID.expect((if (offered) 1 else 2).U)
        dut.clock.step()
        dut.io.occupancy.expect(1.U)
        if (!offered) {
          dut.io.out.valid.expect(false.B)
          dut.io.mshrInfo(0).valid.poke(false.B)
          dut.clock.step()
        }
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.txnID.expect((if (offered) 2 else 1).U)
        dut.clock.step()
        dut.io.empty.expect(true.B)
        dut.io.out.valid.expect(false.B)
      }
    }
  }

  it should "merge an ordinary read after the first beat of a matching prefetch" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new RequestBuffer(p)) { dut =>
      init(dut, p)
      dut.io.mshrInfo(0).valid.poke(true.B)
      dut.io.mshrInfo(0).bits.isPrefetch.poke(true.B)
      dut.io.mshrInfo(0).bits.wCompFirst.poke(true.B)
      dut.io.mshrInfo(0).bits.prefetchMergeClosed.poke(false.B)
      dut.io.mshrInfo(0).bits.set.poke(1.U)
      dut.io.mshrInfo(0).bits.tag.poke("h123".U)
      driveRead(dut, p)
      dut.io.in.valid.poke(true.B)
      dut.io.in.ready.expect(true.B)
      dut.io.aMergeTask.valid.expect(true.B)
      dut.io.out.valid.expect(false.B) // merge is the sole consumer of this request
      dut.io.aMergeTask.bits.id.expect(0.U)
    }
  }
}

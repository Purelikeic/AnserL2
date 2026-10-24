package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class DirectoryPolicyProbe(p: CacheParams) extends Directory(p.copy(debugObservation = true)) {
  // Test-only observation boundary; no production Directory ports are added.
  val policy = IO(new Bundle {
    val set = Input(UInt(p.setBits.W))
    val rrpv = Output(Vec(p.ways, UInt(2.W)))
    val origin = Output(Vec(p.ways, Bool()))
    val psel = Output(UInt(10.W))
  })
  replacerArray.io.observeAddr := policy.set
  originArray.io.observeAddr := policy.set
  policy.rrpv := replacerArray.io.observed
  policy.origin := VecInit(originArray.io.observed.map(_.asBool))
  policy.psel := dueling.io.psel
}

class DirectorySpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def awaitReset(dut: Directory, p: CacheParams): Unit = dut.clock.step(p.sets)

  private def clearInputs(dut: Directory, p: CacheParams): Unit = {
    dut.io.read.valid.poke(false.B)
    dut.io.observeSet.poke(0.U)
    dut.io.observeWay.poke(0.U)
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

  it should "observe current tag and client storage without reserving the functional read port" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2,
      debugObservation = true)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
      for (set <- 0 until p.sets; way <- 0 until p.ways) {
        dut.io.observeSet.poke(set.U)
        dut.io.observeWay.poke(way.U)
        dut.io.observed.state.expect(0.U)
        dut.io.observed.client.expect(false.B)
        dut.io.read.ready.expect(true.B)
      }
      dut.io.observeSet.poke(1.U)
      dut.io.observeWay.poke(1.U)
      dut.io.metaWReq.valid.poke(true.B)
      dut.io.metaWReq.bits.set.poke(1.U)
      dut.io.metaWReq.bits.way.poke(1.U)
      dut.io.metaWReq.bits.meta.state.poke(CacheState.UC)
      dut.io.metaWReq.bits.meta.client.poke(true.B)
      dut.io.metaWReq.bits.meta.clientState.poke(2.U)
      dut.io.metaWReq.bits.meta.clientID.poke(5.U)
      dut.io.tagWReq.valid.poke(true.B)
      dut.io.tagWReq.bits.set.poke(1.U)
      dut.io.tagWReq.bits.way.poke(1.U)
      dut.io.tagWReq.bits.tag.poke(17.U)
      // Offered writes are not current stored state before the active edge.
      dut.io.observed.state.expect(0.U)
      dut.io.observed.client.expect(false.B)
      dut.io.read.ready.expect(false.B)
      dut.clock.step()
      clearInputs(dut, p)
      dut.io.observeSet.poke(1.U)
      dut.io.observeWay.poke(1.U)
      dut.io.observed.tag.expect(17.U)
      dut.io.observed.state.expect(2.U)
      dut.io.observed.client.expect(true.B)
      dut.io.observed.clientID.expect(5.U)
      dut.io.observed.clientState.expect(2.U)
      // A functional lookup of the stored line proceeds while the observation
      // address changes independently; no policy update is eligible for ReadOnce.
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.set.poke(1.U)
      dut.io.read.bits.tag.poke(17.U)
      dut.io.read.bits.wayMask.poke(3.U)
      dut.io.read.bits.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.read.bits.channel.poke(TaskChannel.Req)
      dut.io.read.ready.expect(true.B)
      dut.io.observeSet.poke(0.U)
      dut.io.observed.client.expect(false.B)
      dut.clock.step()
      dut.io.read.valid.poke(false.B)
      dut.io.observeSet.poke(1.U)
      dut.io.observed.clientID.expect(5.U)
      dut.clock.step()
      dut.io.resp.valid.expect(true.B)
      dut.io.resp.bits.hit.expect(true.B)
      dut.io.resp.bits.way.expect(1.U)
      dut.io.resp.bits.meta.clientID.expect(5.U)
      dut.io.read.ready.expect(true.B)
    }
  }

  it should "reuse the reserved victim way for final installation" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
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
    val p = CacheParams(capacityBytes = 512, ways = 4, lineBytes = 8, beatBytes = 4)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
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
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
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

  it should "apply package updates at s3 while excluding reserved replays and counting retry misses" in {
    val p = CacheParams(capacityBytes = 65536, ways = 2, mshrCount = 2)
    test(new DirectoryPolicyProbe(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
      dut.policy.set.poke(0.U)
      def refill(mask: Int): Unit = {
        dut.io.read.valid.poke(true.B)
        dut.io.read.bits.channel.poke(TaskChannel.Req)
        dut.io.read.bits.opcode.poke(InternalOpcode.ReadShared)
        dut.io.read.bits.set.poke(0.U)
        dut.io.read.bits.tag.poke(99.U)
        dut.io.read.bits.refill.poke(true.B)
        dut.io.read.bits.wayMask.poke(mask.U)
        dut.io.read.bits.mshrId.poke(0.U)
        dut.clock.step()
        dut.io.read.valid.poke(false.B)
        dut.clock.step()
        dut.io.replResp.valid.expect(true.B)
      }
      refill(0) // no eligible way: CPL2 PSEL counts even though no RRPV write occurs
      dut.io.replResp.bits.retry.expect(true.B)
      dut.policy.psel.expect(512.U)
      dut.io.read.ready.expect(true.B)
      dut.clock.step()
      dut.policy.psel.expect(513.U)
      dut.policy.rrpv(0).expect(2.U)
      refill(3)
      dut.io.replResp.bits.retry.expect(false.B)
      dut.io.replResp.bits.way.expect(0.U)
      dut.policy.psel.expect(513.U)
      dut.policy.rrpv(0).expect(2.U)
      dut.io.read.ready.expect(false.B)
      dut.clock.step()
      dut.policy.psel.expect(514.U)
      dut.policy.rrpv(0).expect(0.U)
      dut.policy.origin(0).expect(false.B)
      // Selected way/tag/meta remain owned even with an empty request mask.
      dut.io.msInfo(0).valid.poke(true.B)
      dut.io.msInfo(0).bits.wReplResp.poke(true.B)
      dut.io.msInfo(0).bits.way.poke(1.U)
      dut.io.msInfo(0).bits.set.poke(0.U)
      dut.io.msInfo(0).bits.blockRefill.poke(true.B)
      dut.io.msInfo(0).bits.metaTag.poke(17.U)
      dut.io.msInfo(0).bits.meta.state.poke(CacheState.UD)
      refill(0)
      dut.io.replResp.bits.retry.expect(false.B)
      dut.io.replResp.bits.way.expect(1.U)
      dut.io.replResp.bits.tag.expect(17.U)
      dut.io.replResp.bits.meta.state.expect(CacheState.UD)
      dut.io.read.ready.expect(true.B)
      dut.clock.step()
      dut.policy.psel.expect(514.U)
      dut.policy.rrpv(1).expect(2.U)
    }
  }

  it should "classify Compact demand Stash and first-use or reused EVT accesses" in {
    val p = CacheParams(capacityBytes = 65536, ways = 2, mshrCount = 2)
    test(new DirectoryPolicyProbe(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
      for (set <- Seq(0, 71)) {
        dut.io.metaWReq.valid.poke(true.B)
        dut.io.metaWReq.bits.set.poke(set.U)
        dut.io.metaWReq.bits.way.poke(0.U)
        dut.io.metaWReq.bits.meta.state.poke(CacheState.UC)
        dut.io.metaWReq.bits.meta.prefetch.poke(false.B)
        dut.io.tagWReq.valid.poke(true.B)
        dut.io.tagWReq.bits.set.poke(set.U)
        dut.io.tagWReq.bits.way.poke(0.U)
        dut.io.tagWReq.bits.tag.poke(17.U)
        dut.clock.step()
      }
      clearInputs(dut, p)
      def access(set: Int, channel: UInt, opcode: UInt, refill: Boolean = false,
                 prefetch: Boolean = false): Unit = {
        dut.policy.set.poke(set.U)
        dut.io.read.valid.poke(true.B)
        dut.io.read.bits.set.poke(set.U)
        dut.io.read.bits.tag.poke((if (refill) 99 else 17).U)
        dut.io.read.bits.channel.poke(channel)
        dut.io.read.bits.opcode.poke(opcode)
        dut.io.read.bits.refill.poke(refill.B)
        dut.io.read.bits.refillPrefetch.poke(prefetch.B)
        dut.io.read.bits.wayMask.poke(3.U)
        dut.clock.step()
        dut.io.read.valid.poke(false.B)
        dut.clock.step(2)
      }
      access(71, TaskChannel.Evt, InternalOpcode.Evict)
      dut.policy.rrpv(0).expect(3.U) // BRRIP leader first release
      dut.policy.origin(0).expect(true.B)
      access(0, TaskChannel.Evt, InternalOpcode.WriteBackFull)
      dut.policy.rrpv(0).expect(2.U) // SRRIP leader first release
      dut.policy.origin(0).expect(true.B)
      access(0, TaskChannel.Evt, InternalOpcode.Evict)
      dut.policy.rrpv(0).expect(0.U) // reused release
      access(71, TaskChannel.Req, InternalOpcode.StashShared)
      dut.policy.rrpv(0).expect(3.U) // prefetch hit does not promote
      access(71, TaskChannel.Req, InternalOpcode.ReadOnce)
      dut.policy.rrpv(0).expect(3.U) // existing non-persistent qualification
      access(71, TaskChannel.Req, InternalOpcode.ReadShared)
      dut.policy.rrpv(0).expect(0.U)
      access(0, TaskChannel.Req, InternalOpcode.StashShared, refill = true, prefetch = true)
      dut.policy.rrpv(1).expect(1.U) // invalid-way prefetch refill
      dut.policy.rrpv(0).expect(0.U) // no peer aging on invalid insertion
      dut.policy.origin(1).expect(false.B)
      // CPL2 Directory takes prefetch classification from victim metadata on EVT.
      dut.io.metaWReq.valid.poke(true.B)
      dut.io.metaWReq.bits.set.poke(0.U)
      dut.io.metaWReq.bits.way.poke(0.U)
      dut.io.metaWReq.bits.meta.state.poke(CacheState.UC)
      dut.io.metaWReq.bits.meta.prefetch.poke(true.B)
      dut.clock.step()
      dut.io.metaWReq.valid.poke(false.B)
      access(0, TaskChannel.Evt, InternalOpcode.Evict)
      dut.policy.rrpv(0).expect(2.U) // prefetched release stays cold even after reuse
    }
  }

  it should "exclude occupied and masked ways even when an excluded way is invalid" in {
    val p = CacheParams(capacityBytes = 2048, ways = 4, mshrCount = 4)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
      // Only way 2 is valid; invalid ways 0/1 are masked/occupied, way 3 is masked.
      dut.io.metaWReq.valid.poke(true.B)
      dut.io.metaWReq.bits.set.poke(0.U)
      dut.io.metaWReq.bits.way.poke(2.U)
      dut.io.metaWReq.bits.meta.state.poke(CacheState.UD)
      dut.clock.step()
      clearInputs(dut, p)
      dut.io.msInfo(1).valid.poke(true.B)
      dut.io.msInfo(1).bits.set.poke(0.U)
      dut.io.msInfo(1).bits.way.poke(1.U)
      dut.io.msInfo(1).bits.dirHit.poke(true.B)
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.set.poke(0.U)
      dut.io.read.bits.tag.poke(99.U)
      dut.io.read.bits.refill.poke(true.B)
      dut.io.read.bits.wayMask.poke(6.U)
      dut.clock.step()
      dut.io.read.valid.poke(false.B)
      dut.clock.step()
      dut.io.replResp.bits.retry.expect(false.B)
      dut.io.replResp.bits.way.expect(2.U)
    }
  }

  it should "retry a refill when every allowed way is held by an MSHR" in {
    val p = CacheParams(capacityBytes = 256, ways = 4, lineBytes = 8, beatBytes = 4, mshrCount = 4)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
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

  it should "initialize every set to the invalid entry through the reset scan" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
      dut.io.read.ready.expect(true.B)
      for (set <- 0 until p.sets) {
        dut.io.read.valid.poke(true.B)
        dut.io.read.bits.set.poke(set.U)
        dut.io.read.bits.tag.poke(1.U)
        dut.io.read.bits.wayMask.poke(3.U)
        dut.clock.step()
        dut.io.read.valid.poke(false.B)
        dut.clock.step()
        dut.io.resp.valid.expect(true.B)
        dut.io.resp.bits.hit.expect(false.B)
        dut.io.resp.bits.meta.state.expect(CacheState.I)
      }
    }
  }

  it should "keep observed outputs constant zero unless debug observation is enabled" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new Directory(p)) { dut =>
      clearInputs(dut, p)
      awaitReset(dut, p)
      dut.io.metaWReq.valid.poke(true.B)
      dut.io.metaWReq.bits.set.poke(1.U)
      dut.io.metaWReq.bits.way.poke(1.U)
      dut.io.metaWReq.bits.meta.state.poke(CacheState.UC)
      dut.io.metaWReq.bits.meta.client.poke(true.B)
      dut.io.metaWReq.bits.meta.clientID.poke(5.U)
      dut.io.tagWReq.valid.poke(true.B)
      dut.io.tagWReq.bits.set.poke(1.U)
      dut.io.tagWReq.bits.way.poke(1.U)
      dut.io.tagWReq.bits.tag.poke(17.U)
      dut.clock.step()
      clearInputs(dut, p)
      dut.io.observeSet.poke(1.U)
      dut.io.observeWay.poke(1.U)
      dut.io.observed.tag.expect(0.U)
      dut.io.observed.state.expect(0.U)
      dut.io.observed.client.expect(false.B)
      dut.io.observed.clientID.expect(0.U)
    }
  }
}

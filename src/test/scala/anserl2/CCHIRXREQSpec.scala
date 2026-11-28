package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CCHIRXREQSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def clear(dut: CCHIRXREQ): Unit = {
    dut.io.req.valid.poke(false.B)
    dut.io.prefetchTask.valid.poke(false.B)
    dut.io.task.ready.poke(true.B)
    dut.io.vaddr.poke("h55aa".U)
    dut.io.req.bits.excl.poke(false.B)
    dut.io.req.bits.order.poke(0.U)
    dut.io.req.bits.ns.poke(false.B)
  }

  it should "map a supported request and preserve its transaction context" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHIRXREQ(c, p)) { dut =>
      clear(dut)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadUnique)
      dut.io.req.bits.addr.poke("h123456789abc".U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke("h12".U)
      dut.io.req.bits.tgtID.poke("h34".U)
      dut.io.req.bits.txnID.poke("h56".U)
      dut.io.req.bits.expCompData.poke(true.B)
      dut.io.req.bits.traceTag.poke(true.B)
      dut.io.req.bits.tagAlias.poke(1.U)
      dut.io.task.valid.expect(true.B)
      dut.io.req.ready.expect(true.B)
      dut.io.task.bits.opcode.expect(InternalOpcode.ReadUnique)
      dut.io.task.bits.srcID.expect("h12".U)
      dut.io.task.bits.tgtID.expect("h34".U)
      dut.io.task.bits.txnID.expect("h56".U)
      dut.io.task.bits.expCompData.expect(true.B)
      dut.io.task.bits.upstreamTraceTag.expect(true.B)
      dut.io.task.bits.traceTag.expect(true.B)
      dut.io.task.bits.alias.expect(1.U)
      dut.io.task.bits.txTarget.expect(3.U)
      dut.io.task.bits.wayMask.expect("b11".U)
    }
  }

  it should "leave the internal alias clear when TagAlias_Width is zero" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, aliasBits = 0)
    val c = CompactChiParams(tagAliasBits = 0)
    test(new CCHIRXREQ(c, p)) { dut =>
      clear(dut)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.alias.expect(0.U)
    }
  }

  it should "preserve a multi-bit TagAlias instead of reducing it with orR" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32, aliasBits = 2)
    val c = CompactChiParams(tagAliasBits = 2)
    test(new CCHIRXREQ(c, p)) { dut =>
      clear(dut)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadUnique)
      dut.io.req.bits.addr.poke("h123456789abc".U)
      dut.io.req.bits.tagAlias.poke(2.U)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.alias.expect(2.U)
    }
  }

  it should "request one CompStash only when the requester expects it" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHIRXREQ(c, p)) { dut =>
      clear(dut)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.StashShared)
      dut.io.req.bits.srcID.poke(7.U)
      dut.io.req.bits.txnID.poke(19.U)
      dut.io.req.bits.expCompStash.poke(true.B)
      dut.io.task.bits.txTarget.expect(1.U)
      dut.io.req.bits.expCompStash.poke(false.B)
      dut.io.task.bits.txTarget.expect(0.U)
    }
  }

  it should "give an upstream request priority over a local prefetch" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHIRXREQ(c, p)) { dut =>
      clear(dut)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke("h4000".U)
      dut.io.prefetchTask.valid.poke(true.B)
      dut.io.prefetchTask.bits.address.poke("h8000".U)
      dut.io.prefetchTask.bits.unique.poke(true.B)
      dut.io.req.ready.expect(true.B)
      dut.io.prefetchTask.ready.expect(false.B)
      dut.io.task.bits.opcode.expect(InternalOpcode.ReadShared)
    }
  }

  it should "let a later upstream request overtake a stalled local prefetch" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHIRXREQ(c, p)) { dut =>
      clear(dut)
      dut.io.task.ready.poke(false.B)
      dut.io.prefetchTask.valid.poke(true.B)
      dut.io.prefetchTask.bits.address.poke("h8000".U)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.fromL2pft.expect(true.B)
      dut.io.prefetchTask.ready.expect(false.B)
      dut.clock.step()

      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke("h4000".U)
      dut.io.task.ready.poke(true.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.opcode.expect(InternalOpcode.ReadShared)
      dut.io.req.ready.expect(true.B)
      dut.io.prefetchTask.ready.expect(false.B)
      dut.clock.step()

      dut.io.req.valid.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.fromL2pft.expect(true.B)
      dut.io.task.bits.prefetchAddress.expect("h8000".U)
      dut.io.prefetchTask.ready.expect(true.B)
      dut.clock.step()
    }
  }

  it should "turn a prefetch into a local Stash request when the request port is idle" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHIRXREQ(c, p)) { dut =>
      clear(dut)
      dut.io.prefetchTask.valid.poke(true.B)
      dut.io.prefetchTask.bits.address.poke("h1234000".U)
      dut.io.prefetchTask.bits.unique.poke(true.B)
      dut.io.prefetchTask.bits.source.poke(2.U)
      dut.io.prefetchTask.bits.traceTag.poke(true.B)
      dut.io.task.bits.opcode.expect(InternalOpcode.StashUnique)
      dut.io.task.bits.prefetchSource.expect(2.U)
      dut.io.task.bits.prefetchAddress.expect("h1234000".U)
      dut.io.task.bits.prefetchTraceTag.expect(true.B)
      dut.io.task.bits.pftResp.expect(true.B)
      dut.io.task.bits.fromL2pft.expect(true.B)
      dut.io.task.bits.txTarget.expect(0.U)
      dut.io.prefetchTask.ready.expect(true.B)
    }
  }

  it should "block an unsupported request from entering the task path" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    test(new CCHIRXREQ(c, p)) { dut =>
      clear(dut)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke("h05".U)
      dut.io.task.valid.expect(false.B)
      dut.io.req.ready.expect(false.B)
    }
  }

  it should "reject a non-zero cacheable order at the boundary" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val c = CompactChiParams(tagAliasBits = 1)
    assertThrows[ChiselAssertionError] {
      test(new CCHIRXREQ(c, p)) { dut =>
        clear(dut)
        dut.io.req.valid.poke(true.B)
        dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadUnique)
        dut.io.req.bits.order.poke(2.U)
        dut.clock.step()
      }
    }
  }
}

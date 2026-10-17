package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class RetryOwnerCtlSpec extends AnyFlatSpec with ChiselScalatestTester {
  private val p = CacheParams(mshrCount = 2)
  it should "route a matching issuer past an unmatched early pCrdGrant" in {
    test(new RetryOwnerCtl(ChiParams(), p)) { dut =>
      dut.io.retry.valid.poke(false.B)
      dut.io.routed.ready.poke(false.B)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.io.pCrdGrant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.io.pCrdGrant.bits.srcID.poke(8.U)
      dut.io.pCrdGrant.bits.pCrdType.poke(1.U)
      dut.clock.step()
      dut.io.pCrdGrant.bits.srcID.poke(9.U)
      dut.io.pCrdGrant.bits.pCrdType.poke(2.U)
      dut.io.retry.valid.poke(true.B)
      dut.io.retry.bits.txnID.poke(2.U)
      dut.io.retry.bits.srcID.poke(9.U)
      dut.io.retry.bits.pCrdType.poke(2.U)
      dut.clock.step()
      dut.io.retry.valid.poke(false.B)
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect(2.U)
      dut.clock.step()
      dut.io.retry.valid.poke(true.B)
      dut.io.retry.bits.txnID.poke(0.U)
      dut.io.retry.bits.srcID.poke(8.U)
      dut.io.retry.bits.pCrdType.poke(1.U)
      dut.clock.step()
      dut.io.retry.valid.poke(false.B)
      for (_ <- 0 until 5) {
        dut.io.routed.bits.owner.expect(2.U)
        dut.io.routed.bits.pCrdGrant.srcID.expect(9.U)
        dut.io.routed.bits.pCrdGrant.pCrdType.expect(2.U)
        dut.clock.step()
      }
      dut.io.routed.ready.poke(true.B)
      dut.clock.step()
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect(0.U)
      dut.io.routed.bits.pCrdGrant.srcID.expect(8.U)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
    }
  }

  it should "give each pCrdGrant to only one of two slices waiting for the same credit" in {
    test(new RetryOwnerCtl(ChiParams(), p)) { dut =>
      dut.io.retry.valid.poke(false.B)
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.ready.poke(false.B)
      for (owner <- Seq(0, 2)) {
        dut.io.retry.valid.poke(true.B)
        dut.io.retry.bits.txnID.poke(owner.U)
        dut.io.retry.bits.srcID.poke(8.U)
        dut.io.retry.bits.pCrdType.poke(3.U)
        dut.clock.step()
      }
      dut.io.retry.valid.poke(false.B)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.io.pCrdGrant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.io.pCrdGrant.bits.srcID.poke(8.U)
      dut.io.pCrdGrant.bits.pCrdType.poke(3.U)
      dut.io.pCrdGrant.bits.txnID.poke("hfff".U) // PCrdGrant TxnID does not select a Slice
      dut.clock.step()
      dut.io.pCrdGrant.valid.poke(false.B)
      for (_ <- 0 until 4) {
        dut.io.routed.valid.expect(true.B)
        dut.io.routed.bits.owner.expect(0.U)
        dut.clock.step()
      }
      dut.io.routed.ready.poke(true.B)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.clock.step()
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect(2.U)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
    }
  }
  it should "share credits between Cacheable and MMIO owners with simultaneous RetryAck and PCrdGrant" in {
    test(new RetryOwnerCtl(ChiParams(), p)) { dut =>
      dut.io.routed.ready.poke(false.B)
      dut.io.retry.valid.poke(true.B)
      dut.io.retry.bits.txnID.poke(2048.U)
      dut.io.retry.bits.srcID.poke(8.U)
      dut.io.retry.bits.pCrdType.poke(3.U)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.io.pCrdGrant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.io.pCrdGrant.bits.txnID.poke(4095.U)
      dut.io.pCrdGrant.bits.srcID.poke(8.U)
      dut.io.pCrdGrant.bits.pCrdType.poke(3.U)
      dut.clock.step()
      dut.io.retry.valid.poke(false.B)
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.bits.owner.expect((1 << (p.mshrBits + p.sliceBits)).U)
      dut.clock.step() // Lock the MMIO route while it is stalled.
      dut.io.retry.valid.poke(true.B)
      dut.io.retry.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.retry.valid.poke(false.B)
      dut.io.routed.ready.poke(true.B)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
      dut.io.ownerCount.expect(1.U)
      dut.io.creditCount.expect(0.U)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.clock.step()
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect(0.U)
      dut.clock.step()
      dut.io.ownerCount.expect(0.U)
      dut.io.creditCount.expect(0.U)
    }
  }

  it should "provide one credit slot per Cacheable owner plus the MMIO owner" in {
    test(new RetryOwnerCtl(ChiParams(), p)) { dut =>
      dut.io.retry.valid.poke(false.B)
      dut.io.routed.ready.poke(false.B)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.io.pCrdGrant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      val capacity = (1 << (p.mshrBits + p.sliceBits)) + 1
      for (n <- 0 until capacity) {
        dut.io.pCrdGrant.ready.expect(true.B)
        dut.io.pCrdGrant.bits.srcID.poke((n + 8).U)
        dut.io.pCrdGrant.bits.pCrdType.poke(3.U)
        dut.clock.step()
      }
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.pCrdGrant.ready.expect(false.B)
      dut.io.creditCount.expect(capacity.U)
      dut.io.routed.valid.expect(false.B)
    }
  }

  it should "hold an early pCrdGrant until its RetryAck identifies an owner" in {
    test(new RetryOwnerCtl(ChiParams(), p)) { dut =>
      dut.io.retry.valid.poke(false.B)
      dut.io.routed.ready.poke(true.B)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.io.pCrdGrant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.io.pCrdGrant.bits.srcID.poke(9.U)
      dut.io.pCrdGrant.bits.pCrdType.poke(4.U)
      dut.clock.step()
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.valid.expect(false.B)
      dut.io.ownerCount.expect(0.U)
      dut.io.creditCount.expect(1.U) // No output activity, but an early credit remains owned.
      dut.clock.step(3)
      dut.io.retry.valid.poke(true.B)
      dut.io.retry.bits.txnID.poke(5.U)
      dut.io.retry.bits.srcID.poke(9.U)
      dut.io.retry.bits.pCrdType.poke(4.U)
      dut.clock.step()
      dut.io.retry.valid.poke(false.B)
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect(5.U)
      dut.io.routed.bits.pCrdGrant.txnID.expect(5.U)
      dut.io.ownerCount.expect(1.U)
      dut.io.creditCount.expect(1.U)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
      dut.io.ownerCount.expect(0.U)
      dut.io.creditCount.expect(0.U)
    }
  }

  it should "cover the first and last of sixteen MMIO owners and reuse a released owner" in {
    val wideP = CacheParams(mshrCount = 2)
    val cacheEntries = 1 << (wideP.mshrBits + wideP.sliceBits)
    val firstMmioTxn = BigInt(1) << (ChiParams().txnIdBits - 1)
    val lastMmioTxn = firstMmioTxn + 15
    test(new RetryOwnerCtl(ChiParams(), wideP, mmioEntries = 16)) { dut =>
      dut.io.routed.ready.poke(true.B)
      dut.io.retry.valid.poke(true.B)
      dut.io.retry.bits.txnID.poke(firstMmioTxn.U)
      dut.io.retry.bits.srcID.poke(8.U)
      dut.io.retry.bits.pCrdType.poke(3.U)
      dut.clock.step()
      dut.io.retry.bits.txnID.poke(lastMmioTxn.U)
      dut.clock.step()
      dut.io.retry.valid.poke(false.B)
      dut.io.ownerCount.expect(2.U)

      dut.io.pCrdGrant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.io.pCrdGrant.bits.txnID.poke("hfff".U)
      dut.io.pCrdGrant.bits.srcID.poke(8.U)
      dut.io.pCrdGrant.bits.pCrdType.poke(3.U)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.clock.step()
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect(cacheEntries.U)
      dut.io.routed.bits.pCrdGrant.txnID.expect(cacheEntries.U)
      dut.clock.step()
      dut.io.ownerCount.expect(1.U)

      dut.io.pCrdGrant.valid.poke(true.B)
      dut.clock.step()
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect((cacheEntries + 15).U)
      dut.io.routed.bits.pCrdGrant.txnID.expect((cacheEntries + 15).U)
      dut.clock.step()
      dut.io.ownerCount.expect(0.U)

      // The last entry's owner slot is reusable after its credit is consumed.
      dut.io.retry.valid.poke(true.B)
      dut.io.retry.bits.txnID.poke(lastMmioTxn.U)
      dut.io.retry.bits.srcID.poke(10.U)
      dut.io.retry.bits.pCrdType.poke(5.U)
      dut.clock.step()
      dut.io.retry.valid.poke(false.B)
      dut.io.pCrdGrant.bits.srcID.poke(10.U)
      dut.io.pCrdGrant.bits.pCrdType.poke(5.U)
      dut.io.pCrdGrant.valid.poke(true.B)
      dut.clock.step()
      dut.io.pCrdGrant.valid.poke(false.B)
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect((cacheEntries + 15).U)
      dut.clock.step()
      dut.io.ownerCount.expect(0.U)
    }
  }
}

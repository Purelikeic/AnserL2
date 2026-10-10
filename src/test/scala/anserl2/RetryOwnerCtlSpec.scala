package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class RetryOwnerCtlSpec extends AnyFlatSpec with ChiselScalatestTester {
  private val p = CacheParams(mshrCount = 2)
  it should "route a matching issuer past an unmatched early grant" in {
    test(new RetryOwnerCtl(ChiParams(), p)) { dut =>
      dut.io.retry.valid.poke(false.B)
      dut.io.routed.ready.poke(false.B)
      dut.io.grant.valid.poke(true.B)
      dut.io.grant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.io.grant.bits.srcID.poke(8.U)
      dut.io.grant.bits.pCrdType.poke(1.U)
      dut.clock.step()
      dut.io.grant.bits.srcID.poke(9.U)
      dut.io.grant.bits.pCrdType.poke(2.U)
      dut.io.retry.valid.poke(true.B)
      dut.io.retry.bits.txnID.poke(2.U)
      dut.io.retry.bits.srcID.poke(9.U)
      dut.io.retry.bits.pCrdType.poke(2.U)
      dut.clock.step()
      dut.io.retry.valid.poke(false.B)
      dut.io.grant.valid.poke(false.B)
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
        dut.io.routed.bits.grant.srcID.expect(9.U)
        dut.io.routed.bits.grant.pCrdType.expect(2.U)
        dut.clock.step()
      }
      dut.io.routed.ready.poke(true.B)
      dut.clock.step()
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect(0.U)
      dut.io.routed.bits.grant.srcID.expect(8.U)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
    }
  }

  it should "give each grant to only one of two slices waiting for the same credit" in {
    test(new RetryOwnerCtl(ChiParams(), p)) { dut =>
      dut.io.retry.valid.poke(false.B)
      dut.io.grant.valid.poke(false.B)
      dut.io.routed.ready.poke(false.B)
      for (owner <- Seq(0, 2)) {
        dut.io.retry.valid.poke(true.B)
        dut.io.retry.bits.txnID.poke(owner.U)
        dut.io.retry.bits.srcID.poke(8.U)
        dut.io.retry.bits.pCrdType.poke(3.U)
        dut.clock.step()
      }
      dut.io.retry.valid.poke(false.B)
      dut.io.grant.valid.poke(true.B)
      dut.io.grant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.io.grant.bits.srcID.poke(8.U)
      dut.io.grant.bits.pCrdType.poke(3.U)
      dut.io.grant.bits.txnID.poke("hfff".U) // PCrdGrant TxnID does not select a Slice
      dut.clock.step()
      dut.io.grant.valid.poke(false.B)
      for (_ <- 0 until 4) {
        dut.io.routed.valid.expect(true.B)
        dut.io.routed.bits.owner.expect(0.U)
        dut.clock.step()
      }
      dut.io.routed.ready.poke(true.B)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
      dut.io.grant.valid.poke(true.B)
      dut.clock.step()
      dut.io.grant.valid.poke(false.B)
      dut.io.routed.valid.expect(true.B)
      dut.io.routed.bits.owner.expect(2.U)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
    }
  }
  it should "hold an early grant until its RetryAck identifies an owner" in {
    test(new RetryOwnerCtl(ChiParams(), p)) { dut =>
      dut.io.retry.valid.poke(false.B)
      dut.io.routed.ready.poke(true.B)
      dut.io.grant.valid.poke(true.B)
      dut.io.grant.bits.opcode.poke(DownstreamResponseOpcode.PCrdGrant)
      dut.io.grant.bits.srcID.poke(9.U)
      dut.io.grant.bits.pCrdType.poke(4.U)
      dut.clock.step()
      dut.io.grant.valid.poke(false.B)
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
      dut.io.routed.bits.grant.txnID.expect(5.U)
      dut.io.ownerCount.expect(1.U)
      dut.io.creditCount.expect(1.U)
      dut.clock.step()
      dut.io.routed.valid.expect(false.B)
      dut.io.ownerCount.expect(0.U)
      dut.io.creditCount.expect(0.U)
    }
  }
}

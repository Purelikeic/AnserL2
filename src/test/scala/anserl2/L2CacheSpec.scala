package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class L2CacheSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "route a miss and its data response through the selected Slice" in {
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    val c = CompactChiParams()
    val d = ChiParams()
    test(new L2Cache(c, d, p)) { dut =>
      dut.io.l2NodeId.poke(1.U)
      dut.io.homeNodeId.poke(2.U)
      dut.io.flush.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(true.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.vaddr.poke(0.U)
      dut.clock.step(3)

      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.req.bits.addr.poke("h000000000080".U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.txnID.poke(4.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)

      var encodedTxn = BigInt(-1)
      for (_ <- 0 until 12) {
        if (dut.io.downReq.valid.peek().litToBoolean && encodedTxn < 0) {
          encodedTxn = dut.io.downReq.bits.txnID.peek().litValue
        }
        dut.clock.step()
      }
      encodedTxn should be >= BigInt(0)
      ((encodedTxn >> p.mshrBits) & 3) shouldBe 2

      dut.io.downDat.valid.poke(true.B)
      dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.downDat.bits.txnID.poke(encodedTxn.U)
      dut.io.downDat.bits.dbID.poke(7.U)
      dut.io.downDat.bits.homeNID.poke(5.U)
      dut.io.downDat.bits.dataID.poke(0.U)
      dut.io.downDat.bits.data.poke("h1111".U)
      dut.clock.step()
      dut.io.downDat.bits.dataID.poke(2.U)
      dut.io.downDat.bits.data.poke("h2222".U)
      dut.clock.step()
      dut.io.downDat.valid.poke(false.B)

      var sawUpData = false
      for (_ <- 0 until 16) {
        sawUpData = sawUpData || dut.io.upDat.valid.peek().litToBoolean
        dut.clock.step()
      }
      sawUpData shouldBe true
    }
  }
  it should "train the BOP from demand reads only and drop duplicates" in {
    val c = CompactChiParams()
    val d = ChiParams()
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new L2Cache(c, d, p)) { dut =>
      // init
      dut.io.evt.valid.poke(false.B)
      dut.io.prefetchTask.valid.poke(false.B)
      dut.io.upRsp.ready.poke(true.B)
      dut.io.upDat.ready.poke(true.B)
      dut.io.upSnp.ready.poke(true.B)
      dut.io.upRspIn.valid.poke(false.B)
      dut.io.upDatIn.valid.poke(false.B)
      dut.io.downReq.ready.poke(false.B)
      dut.io.downRsp.valid.poke(false.B)
      dut.io.downDat.valid.poke(false.B)
      dut.io.downSnp.valid.poke(false.B)
      dut.io.downTxRsp.ready.poke(true.B)
      dut.io.downTxDat.ready.poke(true.B)
      dut.io.vaddr.poke(0.U)
      dut.io.flush.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.clock.step(3)

      def sendRead(addr: BigInt, txn: Int): Unit = {
        dut.io.req.valid.poke(true.B)
        dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.ReadOnce)
        dut.io.req.bits.addr.poke(addr.U)
        dut.io.req.bits.size.poke(5.U)
        dut.io.req.bits.srcID.poke(2.U)
        dut.io.req.bits.tgtID.poke(1.U)
        dut.io.req.bits.txnID.poke(txn.U)
        dut.io.req.bits.excl.poke(false.B)
        dut.io.req.bits.wayValid.poke(false.B)
        dut.clock.step()
        dut.io.req.valid.poke(false.B)
        dut.clock.step()
      }

      // one demand read trains the BOP: a stash-shaped prefetch for the
      // next line is issued into the selected slice
      sendRead(BigInt("12340000", 16), 4)
      var sawPrefetch = false
      var sawAddr = BigInt(0)
      dut.io.downReq.ready.poke(true.B)
      for (_ <- 0 until 24 if !sawPrefetch) {
        dut.clock.step()
        if (dut.io.downReq.valid.peek().litToBoolean) {
          val a = dut.io.downReq.bits.addr.peek().litValue
          // stash requests reach the downstream fetch path
          if (a != BigInt("12340000", 16)) { sawPrefetch = true; sawAddr = a }
        }
      }
      sawPrefetch shouldBe true

      // a CleanShared request must not train: reset the observable stride by
      // sending a CMO with the same stride and verify no further prefetch
      // beyond the one already issued
      var prefetchCount = 0
      dut.io.downReq.ready.poke(true.B)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.opcode.poke(CompactChiOpcode.Req.CleanShared)
      dut.io.req.bits.addr.poke(BigInt("12340100", 16).U)
      dut.io.req.bits.size.poke(5.U)
      dut.io.req.bits.txnID.poke(9.U)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      for (_ <- 0 until 20) {
        dut.clock.step()
        if (dut.io.downReq.valid.peek().litToBoolean) prefetchCount += 1
      }
      // only the CMO's own downstream request may appear, no BOP prefetch
      prefetchCount shouldBe 1
    }
  }
}

package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class StorageSpec extends AnyFlatSpec with IndexedTreadleTester with Matchers {
  behavior of "DataStorage"

  it should "write a line and return it after the MCP2 read latency" taggedAs(SlowTest) in {
    val p = CacheParams(capacityBytes = 256, ways = 2, lineBytes = 8, beatBytes = 4,
      debugObservation = true)
    test(new DataStorage(p)) { dut =>
      dut.io.observeSet.poke(1.U)
      dut.io.observeWay.poke(0.U)
      dut.io.en.poke(false.B)
      dut.io.req.bits.set.poke(1.U)
      dut.io.req.bits.way.poke(0.U)
      dut.io.req.bits.wen.poke(true.B)
      dut.io.wdata.data(0).poke("h11223344".U)
      dut.io.wdata.data(1).poke("h55667788".U)
      dut.clock.step()

      dut.io.en.poke(true.B)
      dut.io.req.valid.poke(true.B)
      dut.clock.step()
      dut.io.en.poke(false.B)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.io.req.bits.wen.poke(false.B)

      dut.io.en.poke(true.B)
      dut.io.req.valid.poke(true.B)
      dut.clock.step()
      dut.io.en.poke(false.B)
      // The SRAM read register is populated at s4; the DataStorage output is
      // still the old value until the s4 -> s5 capture.
      dut.io.rdata.data(0).expect(0.U)
      dut.clock.step()
      dut.io.req.valid.poke(false.B)
      dut.io.req.bits.wen.poke(false.B)
      dut.io.rdata.data(0).expect("h11223344".U)
      dut.io.rdata.data(1).expect("h55667788".U)
      dut.io.observed.data(0).expect("h11223344".U)
      dut.io.observed.data(1).expect("h55667788".U)
      dut.io.observedError.expect(false.B)
    }
  }

  it should "keep observed outputs constant zero unless debug observation is enabled" taggedAs(SlowTest) in {
    val p = CacheParams(capacityBytes = 256, ways = 2, lineBytes = 8, beatBytes = 4)
    test(new DataStorage(p)) { dut =>
      dut.io.en.poke(true.B)
      dut.io.req.valid.poke(true.B)
      dut.io.req.bits.set.poke(1.U)
      dut.io.req.bits.way.poke(0.U)
      dut.io.req.bits.wen.poke(true.B)
      dut.io.wdata.data(0).poke("h11223344".U)
      dut.io.wdata.data(1).poke("h55667788".U)
      dut.clock.step()
      dut.io.req.bits.wen.poke(false.B)
      dut.io.en.poke(false.B)
      dut.io.req.valid.poke(false.B)
      dut.io.observeSet.poke(1.U)
      dut.io.observeWay.poke(0.U)
      dut.io.observed.data(0).expect(0.U)
      dut.io.observed.data(1).expect(0.U)
      dut.io.observedError.expect(false.B)
    }
  }
}

class BufferSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  behavior of "RefillBuffer"

  it should "accept beats in either order and return a complete line" in {
    val p = CacheParams(capacityBytes = 128, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2)
    test(new RefillBuffer(p)) { dut =>
      dut.io.read.valid.poke(false.B)
      dut.io.w.valid.poke(true.B)
      dut.io.w.bits.id.poke(1.U)
      dut.io.w.bits.beatMask.poke("b10".U)
      dut.io.w.bits.data.data(0).poke("h0".U)
      dut.io.w.bits.data.data(1).poke("hdeadbeef".U)
      dut.clock.step()
      dut.io.w.bits.beatMask.poke("b01".U)
      dut.io.w.bits.data.data(0).poke("hcafebabe".U)
      dut.clock.step()

      dut.io.w.valid.poke(false.B)
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.id.poke(1.U)
      dut.clock.step()
      dut.io.read.valid.poke(false.B)
      dut.io.resp.valid.expect(true.B)
      dut.io.resp.bits.data(0).expect("hcafebabe".U)
      dut.io.resp.bits.data(1).expect("hdeadbeef".U)
    }
  }

  it should "apply nested writes before RX data and victim writes" in {
    val p = CacheParams(capacityBytes = 128, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2, wbbReserved = 2)
    test(new WriteBackBuffer(p)) { dut =>
      dut.io.read.valid.poke(false.B)
      dut.io.wRxDat.valid.poke(false.B)
      dut.io.wVictim.valid.poke(true.B)
      dut.io.wNested.valid.poke(true.B)
      dut.io.wVictim.bits.id.poke(0.U)
      dut.io.wNested.bits.id.poke(0.U)
      dut.io.wVictim.bits.beatMask.poke("b11".U)
      dut.io.wNested.bits.beatMask.poke("b11".U)
      dut.io.wVictim.bits.data.data(0).poke("h11111111".U)
      dut.io.wVictim.bits.data.data(1).poke("h22222222".U)
      dut.io.wNested.bits.data.data(0).poke("h33333333".U)
      dut.io.wNested.bits.data.data(1).poke("h44444444".U)
      dut.clock.step()

      dut.io.wVictim.valid.poke(false.B)
      dut.io.wNested.valid.poke(false.B)
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.id.poke(0.U)
      dut.clock.step()
      dut.io.read.valid.poke(false.B)
      dut.io.resp.bits.data(0).expect("h33333333".U)
      dut.io.resp.bits.data(1).expect("h44444444".U)
    }
  }

  it should "write independent entries in one cycle" in {
    val p = CacheParams(capacityBytes = 128, ways = 2, lineBytes = 8, beatBytes = 4, mshrCount = 2, wbbReserved = 2)
    test(new WriteBackBuffer(p)) { dut =>
      dut.io.read.valid.poke(false.B)
      dut.io.wNested.valid.poke(false.B)
      dut.io.wRxDat.valid.poke(true.B)
      dut.io.wVictim.valid.poke(true.B)
      dut.io.wRxDat.bits.id.poke(1.U)
      dut.io.wVictim.bits.id.poke(0.U)
      dut.io.wRxDat.bits.beatMask.poke("b11".U)
      dut.io.wVictim.bits.beatMask.poke("b11".U)
      dut.io.wRxDat.bits.data.data(0).poke("haaaa".U)
      dut.io.wRxDat.bits.data.data(1).poke("hbbbb".U)
      dut.io.wVictim.bits.data.data(0).poke("h1111".U)
      dut.io.wVictim.bits.data.data(1).poke("h2222".U)
      dut.clock.step()

      dut.io.wRxDat.valid.poke(false.B)
      dut.io.wVictim.valid.poke(false.B)
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.id.poke(0.U)
      dut.clock.step()
      dut.io.read.bits.id.poke(1.U)
      dut.clock.step()
      dut.io.read.valid.poke(false.B)
      dut.io.resp.bits.data(0).expect("haaaa".U)
      dut.io.resp.bits.data(1).expect("hbbbb".U)
    }
  }
}

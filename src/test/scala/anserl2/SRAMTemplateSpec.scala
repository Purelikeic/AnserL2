package anserl2

import anserl2.utils.{ClockGate, SRAMTemplate, SplittedSRAM}
import chisel3._
import chiseltest._
import chiseltest.simulator.{VerilatorBackendAnnotation, VerilatorCFlags}
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class ClockGateHarness extends Module {
  val io = IO(new Bundle {
    val enable = Input(Bool())
    val testEnable = Input(Bool())
    val count = Output(UInt(8.W))
  })
  val gate = Module(new ClockGate)
  gate.io.in := clock
  gate.io.en := io.enable || reset.asBool
  gate.io.test_en := io.testEnable
  val count = withClock(gate.io.out) {
    val value = RegInit(0.U(8.W))
    value := value + 1.U
    value
  }
  io.count := count
}

class SRAMTemplateSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "update only masked ways and return successive rows without an extra cycle" taggedAs(SlowTest) in {
    test(new SRAMTemplate(8, 32, ways = 4)) { dut =>
      dut.io.read.valid.poke(false.B)
      dut.io.observeAddr.poke(0.U)
      dut.io.write.valid.poke(true.B)
      for (row <- 0 until 2) {
        dut.io.write.bits.addr.poke(row.U)
        dut.io.write.bits.mask.poke(15.U)
        for (way <- 0 until 4) dut.io.write.bits.data(way).poke((100 * row + way).U)
        dut.clock.step()
      }
      dut.io.write.bits.addr.poke(0.U)
      dut.io.write.bits.mask.poke(4.U)
      dut.io.write.bits.data.foreach(_.poke(999.U))
      dut.clock.step()
      dut.io.write.valid.poke(false.B)
      dut.io.read.valid.poke(true.B)
      for (row <- 0 until 2) {
        dut.io.read.bits.poke(row.U)
        dut.clock.step()
        for (way <- 0 until 4) {
          val expected = if (row == 0 && way == 2) 999 else 100 * row + way
          dut.io.data(way).expect(expected.U)
        }
      }
    }
  }

  it should "reassemble all data partitions and preserve unselected way groups" taggedAs(SlowTest) in {
    test(new SplittedSRAM(8, 64, ways = 4, waySplit = 2, dataSplit = 4)) { dut =>
      dut.io.read.valid.poke(false.B)
      dut.io.observeAddr.poke(0.U)
      dut.io.write.valid.poke(true.B)
      dut.io.write.bits.addr.poke(3.U)
      dut.io.write.bits.mask.poke(15.U)
      val words = (0 until 4).map(w => BigInt("123456789abc0000", 16) + w)
      for (w <- 0 until 4) dut.io.write.bits.data(w).poke(words(w).U)
      dut.clock.step()
      dut.io.write.bits.mask.poke(8.U)
      dut.io.write.bits.data.foreach(_.poke(BigInt("f0e1d2c3b4a59687", 16).U))
      dut.clock.step()
      dut.io.write.valid.poke(false.B)
      dut.io.read.valid.poke(true.B)
      dut.io.read.bits.poke(3.U)
      dut.clock.step()
      for (w <- 0 until 3) dut.io.data(w).expect(words(w).U)
      dut.io.data(3).expect(BigInt("f0e1d2c3b4a59687", 16).U)
    }
  }

  it should "match the reference split-array masked-write experiment across all banks" in {
    val sets = 32
    val ways = 18
    val width = 24
    test(new SplittedSRAM(sets, width, ways, setSplit = 2, waySplit = 3, dataSplit = 4)).withAnnotations(Seq(IndexedTreadle.annotation)) { dut =>
      val masks = new scala.util.Random(12)
      val data = new scala.util.Random(34)
      val addresses = new scala.util.Random(56)
      val expected = Array.fill(sets, ways)(BigInt(0))
      dut.io.observeAddr.poke(0.U)
      dut.io.read.valid.poke(false.B)
      dut.io.write.valid.poke(true.B)
      // SRAM contents are undefined at reset; initialize before expecting them.
      for (set <- 0 until sets) {
        dut.io.write.bits.addr.poke(set.U)
        dut.io.write.bits.mask.poke(((1 << ways) - 1).U)
        dut.io.write.bits.data.foreach(_.poke(0.U))
        dut.clock.step()
      }
      for (_ <- 0 until 16) {
        val set = addresses.nextInt(sets)
        val mask = masks.nextInt(1 << ways)
        dut.io.read.valid.poke(false.B)
        dut.io.write.valid.poke(true.B)
        dut.io.write.bits.addr.poke(set.U)
        dut.io.write.bits.mask.poke(mask.U)
        for (way <- 0 until ways) {
          val value = BigInt(data.nextInt(1 << width))
          dut.io.write.bits.data(way).poke(value.U)
          if ((mask & (1 << way)) != 0) expected(set)(way) = value
        }
        dut.clock.step()
        dut.io.write.valid.poke(false.B)
        dut.io.read.valid.poke(true.B)
        for (row <- Seq(set, set ^ 1)) {
          dut.io.read.bits.poke(row.U)
          dut.clock.step()
          for (way <- 0 until ways) dut.io.data(way).expect(expected(row)(way).U)
        }
      }
    }
  }

  it should "preserve masked SRAM contents across gated idle cycles in native simulation" in {
    test(new SRAMTemplate(8, 24, ways = 4, clockGated = true))
      .withAnnotations(Seq(VerilatorBackendAnnotation,
        VerilatorCFlags(Seq("-DWData=uint32_t")))) { dut =>
      dut.io.read.valid.poke(false.B)
      dut.io.write.valid.poke(false.B)
      dut.io.observeAddr.poke(0.U)
      dut.clock.step(4) // no memory clock edges, contents not yet initialized
      dut.io.write.valid.poke(true.B)
      for (row <- 0 until 2) {
        dut.io.write.bits.addr.poke(row.U)
        dut.io.write.bits.mask.poke(15.U)
        for (way <- 0 until 4) dut.io.write.bits.data(way).poke((0x120000 + row * 256 + way).U)
        dut.clock.step()
      }
      dut.io.write.valid.poke(false.B)
      dut.clock.step(7)
      dut.io.read.valid.poke(true.B)
      for (row <- 0 until 2) {
        dut.io.read.bits.poke(row.U)
        dut.clock.step()
        for (way <- 0 until 4) dut.io.data(way).expect((0x120000 + row * 256 + way).U)
      }
      dut.io.read.valid.poke(false.B)
      dut.clock.step(5)
      dut.io.data.foreach(_.expect(0.U))
      dut.io.write.valid.poke(true.B)
      dut.io.write.bits.addr.poke(0.U)
      dut.io.write.bits.mask.poke(4.U)
      dut.io.write.bits.data.foreach(_.poke(0xa5b6c7.U))
      dut.clock.step()
      dut.io.write.valid.poke(false.B)
      dut.clock.step(5)
      dut.io.read.valid.poke(true.B)
      for (row <- 0 until 2) {
        dut.io.read.bits.poke(row.U)
        dut.clock.step()
        for (way <- 0 until 4) {
          val expected = if (row == 0 && way == 2) 0xa5b6c7 else 0x120000 + row * 256 + way
          dut.io.data(way).expect(expected.U)
        }
      }
      dut.io.read.valid.poke(false.B)
      dut.clock.step()
      dut.io.observed.foreach(_.expect(0.U))
    }
  }

  it should "stop idle clocks without creating enable-transition edges in native simulation" in {
    test(new ClockGateHarness).withAnnotations(Seq(VerilatorBackendAnnotation,
        VerilatorCFlags(Seq("-DWData=uint32_t")))) { dut =>
        dut.io.enable.poke(false.B)
        dut.io.testEnable.poke(false.B)
        dut.clock.step(3)
        dut.io.count.expect(0.U)
        dut.io.enable.poke(true.B)
        dut.io.count.expect(0.U)
        dut.clock.step(2)
        dut.io.count.expect(2.U)
        dut.io.enable.poke(false.B)
        dut.clock.step(3)
        dut.io.count.expect(2.U)
        dut.io.testEnable.poke(true.B)
        dut.io.count.expect(2.U)
        dut.clock.step()
        dut.io.count.expect(3.U)
      }
  }
}

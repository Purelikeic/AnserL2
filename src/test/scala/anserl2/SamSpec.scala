package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class SamLookupHarness(table: Seq[SamEntry]) extends Module {
  val io = IO(new Bundle {
    val addr = Input(UInt(48.W))
    val default = Input(UInt(11.W))
    val tgt = Output(UInt(11.W))
  })
  io.tgt := Sam.lookup(table, io.addr, io.default)
}

class SamSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "use the default Home when the table is empty" in {
    test(new SamLookupHarness(Seq.empty)) { dut =>
      dut.io.default.poke(8.U)
      for (addr <- Seq(0L, 0x1000L, 0xffffffffffc0L)) {
        dut.io.addr.poke(addr.U)
        dut.io.tgt.expect(8.U)
      }
    }
  }

  it should "select the first matching row and fall back on a miss" in {
    // Two 4 KiB-interleaved Homes in the low 1 GiB, a device Home above it,
    // and an overlapping later row that must lose to the earlier match.
    val table = Seq(
      SamEntry(base = 0x0000, mask = 0x3fffefff, nodeId = 4),
      SamEntry(base = 0x1000, mask = 0x3fffefff, nodeId = 5),
      SamEntry(base = 0x40000000L, mask = 0x0fffffff, nodeId = 9),
      SamEntry(base = 0x40000000L, mask = 0x3fffffff, nodeId = 12))
    test(new SamLookupHarness(table)) { dut =>
      dut.io.default.poke(8.U)
      for ((addr, tgt) <- Seq(
        0x00000000L -> 4, 0x00000fc0L -> 4, 0x00001000L -> 5, 0x00003040L -> 5,
        0x3ffff000L -> 5, 0x40000000L -> 9, 0x4fffffc0L -> 9, 0x50000000L -> 12,
        0x80000000L -> 8)) {
        dut.io.addr.poke(addr.U)
        dut.io.tgt.expect(tgt.U, f"address 0x$addr%x")
      }
    }
  }

  it should "reject unaligned rows and oversized node IDs" in {
    assertThrows[IllegalArgumentException](SamEntry(base = 0x10, mask = 0x1f, nodeId = 1))
    assertThrows[IllegalArgumentException](ChiParams(sam = Seq(SamEntry(0, 0xfff, 1 << 11))))
  }
}

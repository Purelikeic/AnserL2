package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class CacheAddressProbe(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val address = Input(UInt(p.addrBits.W))
    val slice = Input(UInt(2.W))
    val set = Output(UInt(p.setBits.W))
    val tag = Output(UInt(p.tagBits.W))
    val restored = Output(UInt(p.addrBits.W))
  })
  io.set := CacheAddress.set(io.address, p)
  io.tag := CacheAddress.tag(io.address, p)
  io.restored := CacheAddress.restore(io.tag, io.set, io.slice, io.address(5, 0))
}

class CacheAddressSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "reject an oversized geometry without overflowing the set stride" in {
    val error = intercept[IllegalArgumentException] {
      CacheParams(ways = 1 << 24)
    }
    assert(error.getMessage.contains("capacityBytes must divide evenly"))
  }

  it should "preserve CPL2 address layout for the default and four-way geometries" in {
    val geometries = Seq(
      (CacheParams(), 512),
      (CacheParams(capacityBytes = 1024 * 1024, ways = 4), 1024),
      (CacheParams(capacityBytes = 512 * 1024, ways = 8), 256),
      (CacheParams(capacityBytes = 512 * 1024, ways = 4), 512)
    )
    for ((p, expectedSets) <- geometries) {
      assert(p.sets == expectedSets)
      test(new CacheAddressProbe(p)) { dut =>
        for (slice <- 0 until p.sliceCount; set <- 0 until p.sets; offset <- Seq(0, 32, 63)) {
          val tag = BigInt("12345", 16)
          val address = (tag << (p.setBits + p.sliceBits + p.lineOffsetBits)) |
            (BigInt(set) << (p.sliceBits + p.lineOffsetBits)) |
            (BigInt(slice) << p.lineOffsetBits) | offset
          dut.io.address.poke(address.U)
          dut.io.slice.poke(slice.U)
          dut.io.set.expect(set.U)
          dut.io.tag.expect(tag.U)
          dut.io.restored.expect(address.U)
        }
      }
    }
  }

  it should "reject non-integral and non-power-of-two derived geometries" in {
    intercept[IllegalArgumentException] {
      CacheParams(capacityBytes = 1000, ways = 8)
    }
    intercept[IllegalArgumentException] {
      CacheParams(capacityBytes = 3 * 4 * 8 * 64, ways = 8)
    }
  }
}

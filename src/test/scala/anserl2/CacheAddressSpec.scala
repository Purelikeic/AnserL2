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
  it should "preserve every local set and restore PA 7:6 for all four slices" in {
    val p = CacheParams()
    test(new CacheAddressProbe(p)) { dut =>
      for (slice <- 0 until 4; set <- 0 until 128; offset <- Seq(0, 32, 63)) {
        val tag = BigInt("12345", 16)
        val address = (tag << 15) | (BigInt(set) << 8) | (BigInt(slice) << 6) | offset
        dut.io.address.poke(address.U)
        dut.io.slice.poke(slice.U)
        dut.io.set.expect(set.U)
        dut.io.tag.expect(tag.U)
        dut.io.restored.expect(address.U)
      }
    }
  }
}

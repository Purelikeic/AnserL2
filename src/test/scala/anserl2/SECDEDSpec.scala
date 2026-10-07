package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class SECDEDProbe(n: Int) extends Module {
  val io = IO(new Bundle {
    val data = Input(UInt(n.W))
    val fault = Input(UInt((n + SECDED.width(n)).W))
    val encoded = Output(UInt((n + SECDED.width(n)).W))
    val decoded = Output(UInt(n.W))
    val corrected = Output(Bool())
    val uncorrectable = Output(Bool())
  })
  io.encoded := SECDED.encode(io.data)
  val (data, corrected, uncorrectable) = SECDED.decode(io.encoded ^ io.fault, n)
  io.decoded := data
  io.corrected := corrected
  io.uncorrectable := uncorrectable
}

class SECDEDLineSweep extends Module {
  private val raw = 512 + SECDED.width(512)
  val io = IO(new Bundle {
    val data = Input(UInt(512.W))
    val done = Output(Bool())
  })
  val bit = RegInit(0.U(Widths.index(raw + 1).W))
  io.done := bit === raw.U
  val fault = chisel3.util.UIntToOH(bit, raw)
  val (decoded, corrected, uncorrectable) = SECDED.decode(SECDED.encode(io.data) ^ fault, 512)
  when (!io.done) {
    assert(decoded === io.data && corrected && !uncorrectable, "single cache-line codeword bit was not corrected")
    bit := bit + 1.U
  }
}

class SECDEDSpec extends AnyFlatSpec with ChiselScalatestTester {
  for (n <- Seq(8, 33)) {
    it should s"correct every single bit and detect every double bit for width $n" in {
      test(new SECDEDProbe(n)) { dut =>
        val raw = n + SECDED.width(n)
        val data = if (n == 8) BigInt(0xa5) else BigInt("1deadbeef", 16)
        dut.io.data.poke(data.U)
        dut.io.fault.poke(0.U)
        if (n == 8) dut.io.encoded.expect("h3a5".U) // independent Hamming layout example
        dut.io.decoded.expect(data.U)
        dut.io.corrected.expect(false.B)
        dut.io.uncorrectable.expect(false.B)
        for (bit <- 0 until raw) {
          dut.io.fault.poke((BigInt(1) << bit).U)
          dut.io.decoded.expect(data.U)
          dut.io.corrected.expect(true.B)
          dut.io.uncorrectable.expect(false.B)
        }
        for (first <- 0 until raw; second <- first + 1 until raw) {
          dut.io.fault.poke(((BigInt(1) << first) | (BigInt(1) << second)).U)
          dut.io.corrected.expect(false.B)
          dut.io.uncorrectable.expect(true.B)
        }
      }
    }
  }
  it should "correct every bit of a full 512-bit cache line codeword" in {
    test(new SECDEDLineSweep) { dut =>
      val data = (BigInt(1) << 511) | BigInt("deadbeef12345678", 16)
      dut.io.data.poke(data.U)
      dut.clock.step(512 + SECDED.width(512))
      dut.io.done.expect(true.B)
    }
  }
}

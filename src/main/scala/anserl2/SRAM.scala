package anserl2

import chisel3._
import chisel3.util._

/** SECDED encode/decode over an arbitrary data width. */
object SECDED {
  /** Hamming check-bit count: 2^c >= n + c + 1, plus one overall parity bit. */
  def width(n: Int): Int = {
    var c = 0
    while ((BigInt(1) << c) < n + c + 1) c += 1
    c + 1
  }

  private def positions(n: Int): Seq[Int] = {
    val checks = width(n) - 1
    (1 to n + checks).filter(x => (x & (x - 1)) != 0)
  }

  /** Codeword layout: Cat(overallParity, checks, data). Hamming positions
    * reserved for checks are powers of two; data occupies the other positions. */
  def encode(data: UInt): UInt = {
    val n = data.getWidth
    val c = width(n) - 1
    val dataPositions = positions(n)
    val checks = Wire(Vec(c, Bool()))
    for (i <- 0 until c) {
      checks(i) := dataPositions.zipWithIndex.collect {
        case (position, j) if ((position >> i) & 1) != 0 => data(j)
      }.reduce(_ ^ _)
    }
    Cat(checks.asUInt.xorR ^ data.xorR, checks.asUInt, data)
  }

  /** Returns corrected data, single-bit-corrected flag, uncorrectable flag. */
  def decode(codeword: UInt, dataWidth: Int): (UInt, Bool, Bool) = {
    val n = dataWidth
    val c = width(n) - 1
    val dataPositions = positions(n)
    val data = codeword(n - 1, 0)
    val storedChecks = codeword(n + c - 1, n)
    val storedParity = codeword(n + c)
    val calcChecks = Wire(Vec(c, Bool()))
    for (i <- 0 until c) {
      calcChecks(i) := dataPositions.zipWithIndex.collect {
        case (position, j) if ((position >> i) & 1) != 0 => data(j)
      }.reduce(_ ^ _)
    }
    val syndrome = storedChecks ^ calcChecks.asUInt
    // Check the received word, including its received check bits.
    val parityBad = storedParity ^ storedChecks.xorR ^ data.xorR
    val corrected = parityBad && syndrome <= (n + c).U
    val uncorrectable = syndrome.orR && !parityBad || parityBad && syndrome > (n + c).U
    val fixed = VecInit(dataPositions.zipWithIndex.map { case (position, j) =>
      data(j) ^ (corrected && syndrome === position.U)
    })
    (fixed.asUInt, corrected, uncorrectable)
  }
}

/**
  * Standalone behavioral SRAM wrapper: one read port and one write port per
  * cycle, registered read data one cycle after the address, deterministic
  * zero initialization for reproducible simulation. With ecc=true every word
  * is stored SECDED-encoded; a single-bit fault in a stored word is corrected
  * silently on read and an uncorrectable fault pulses io.error for exactly
  * the read cycle (aggregated once by the caller gating with its read
  * valid). io.flip is a test-only hook that toggles one stored codeword bit.
  */
class SRAM(val depth: Int, val dataWidth: Int, val ecc: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val ren = Input(Bool())
    val raddr = Input(UInt(log2Ceil(depth).W))
    val rdata = Output(UInt(dataWidth.W))
    val wen = Input(Bool())
    val waddr = Input(UInt(log2Ceil(depth).W))
    val wdata = Input(UInt(dataWidth.W))
    val error = Output(Bool())
    val flip = Input(Valid(new Bundle {
      val addr = UInt(log2Ceil(depth).W)
      val bit = UInt(10.W)
    }))
  })

  private val rawWidth = if (ecc) dataWidth + SECDED.width(dataWidth) else dataWidth
  private val memory = RegInit(VecInit(Seq.fill(depth)(0.U(rawWidth.W))))

  private val writeData = if (ecc) SECDED.encode(io.wdata) else io.wdata
  private val faultMask = UIntToOH(io.flip.bits.bit(Widths.index(rawWidth) - 1, 0), rawWidth)
  when (io.wen) {
    memory(io.waddr) := Mux(io.flip.valid && io.flip.bits.addr === io.waddr,
      writeData ^ faultMask, writeData)
  }
  when (io.flip.valid && !io.wen) {
    memory(io.flip.bits.addr) := memory(io.flip.bits.addr) ^ faultMask
  }
  assert(!io.flip.valid || io.flip.bits.bit < rawWidth.U, "SRAM fault bit is out of range")

  val rdata_q = RegNext(Mux(io.ren, memory(io.raddr), 0.U), 0.U)
  if (ecc) {
    val (data, corrected, uncorrectable) = SECDED.decode(rdata_q, dataWidth)
    io.rdata := data
    io.error := RegNext(io.ren, false.B) && uncorrectable
  } else {
    io.rdata := rdata_q
    io.error := false.B
  }
}

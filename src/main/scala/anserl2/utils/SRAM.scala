package anserl2.utils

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

  /** Codeword layout: Cat(overallParity, checks, data). */
  def encode(data: UInt): UInt = {
    val n = data.getWidth
    val c = width(n) - 1
    val checks = Wire(Vec(c, Bool()))
    for (i <- 0 until c) {
      var acc = false.B
      for (j <- 0 until n) {
        if ((((j + 1) >> i) & 1) != 0) acc = acc ^ data(j)
      }
      checks(i) := acc
    }
    Cat(checks.reduce(_ ^ _) ^ data.xorR, checks.asUInt, data)
  }

  /** Decode for a known data width (the encode counterpart). Returns
    * corrected data, single-bit-corrected flag, uncorrectable flag. */
  def decode(codeword: UInt, dataWidth: Int): (UInt, Bool, Bool) = {
    val n = dataWidth
    val c = width(n) - 1
    val data = codeword(n - 1, 0)
    val storedChecks = codeword(n + c - 1, n)
    val storedParity = codeword(n + c)
    val calcChecks = Wire(Vec(c, Bool()))
    for (i <- 0 until c) {
      var acc = false.B
      for (j <- 0 until n) {
        if ((((j + 1) >> i) & 1) != 0) acc = acc ^ data(j)
      }
      calcChecks(i) := acc
    }
    val calcParity = calcChecks.asUInt.xorR ^ data.xorR
    val syndrome = storedChecks.asUInt ^ calcChecks.asUInt
    val parityBad = storedParity =/= calcParity
    val fixBits = Wire(Vec(n, Bool()))
    fixBits.zipWithIndex.foreach { case (b, j) => b := data(j) }
    val corrected = WireDefault(false.B)
    val uncorrectable = !parityBad && syndrome.orR
    when (parityBad && syndrome.orR && syndrome <= n.U) {
      // single data-bit fault at Hamming position syndrome
      for (j <- 0 until n) {
        when((j + 1).U === syndrome) { fixBits(j) := !data(j) }
      }
      corrected := true.B
    }
    (fixBits.asUInt, corrected, uncorrectable)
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
    val observeAddr = Input(UInt(log2Ceil(depth).W))
    val observedData = Output(UInt(dataWidth.W))
    val observedError = Output(Bool())
    val flip = Input(Valid(new Bundle {
      val addr = UInt(log2Ceil(depth).W)
      val bit = UInt(10.W)
    }))
  })

  private val rawWidth = if (ecc) dataWidth + SECDED.width(dataWidth) else dataWidth
  private val memory = RegInit(VecInit(Seq.fill(depth)(0.U(rawWidth.W))))

  when (io.wen) {
    memory(io.waddr) := Mux(io.flip.valid && io.flip.bits.addr === io.waddr,
      SECDED.encode(io.wdata) ^ (1.U << io.flip.bits.bit),
      SECDED.encode(io.wdata))
  }
  when (io.flip.valid && !io.wen) {
    memory(io.flip.bits.addr) := memory(io.flip.bits.addr) ^ (1.U << io.flip.bits.bit)
  }

  val rdata_q = RegNext(Mux(io.ren, memory(io.raddr), 0.U), 0.U)
  if (ecc) {
    val (data, corrected, uncorrectable) = SECDED.decode(rdata_q, dataWidth)
    io.rdata := data
    io.error := RegNext(io.ren, false.B) && uncorrectable
    val (observed, _, observedUncorrectable) = SECDED.decode(memory(io.observeAddr), dataWidth)
    io.observedData := observed
    io.observedError := observedUncorrectable
  } else {
    io.rdata := rdata_q
    io.error := false.B
    io.observedData := memory(io.observeAddr)
    io.observedError := false.B
  }
}

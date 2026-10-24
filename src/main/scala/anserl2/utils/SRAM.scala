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
  * Standalone SRAM wrapper: one read port and one write port per cycle,
  * registered read data one cycle after the address, and no register-file
  * elaboration of the functional array. With ecc=true every word is stored
  * SECDED-encoded; a single-bit fault in a stored word is corrected silently
  * on read and an uncorrectable fault pulses io.error for exactly the read
  * cycle. io.flip is a test-only fault-injection hook: it corrupts the word
  * written to io.flip.addr in the same cycle.
  *
  * The observed outputs are a debug-only view of the array. When debug=false
  * (the production default) they are constant zero and the functional array
  * has no asynchronous read path. When debug=true a shadow register copy of
  * the stored words provides the combinational observation expected by the
  * storage tests; it is never part of the functional SRAM path.
  */
class SRAM(val depth: Int, val dataWidth: Int, val ecc: Boolean = false,
           val debug: Boolean = false) extends Module {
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
  private val memory = SyncReadMem(depth, UInt(rawWidth.W))

  private val writeData = if (ecc) SECDED.encode(io.wdata) else io.wdata
  private val writeWord = Mux(io.flip.valid && io.flip.bits.addr === io.waddr,
    writeData ^ (1.U << io.flip.bits.bit), writeData)
  when (io.wen) { memory.write(io.waddr, writeWord) }

  // The synchronous read output is valid in the cycle after the request. The
  // explicit zero mux preserves the wrapper's idle-output contract without
  // changing the one-cycle read latency.
  private val memRdata = memory.read(io.raddr, io.ren)
  private val readValid = RegNext(io.ren, false.B)
  if (ecc) {
    val (data, _, uncorrectable) = SECDED.decode(memRdata, dataWidth)
    io.rdata := Mux(readValid, data, 0.U)
    io.error := readValid && uncorrectable
  } else {
    io.rdata := Mux(readValid, memRdata, 0.U)
    io.error := false.B
  }

  if (debug) {
    val shadow = RegInit(VecInit(Seq.fill(depth)(0.U(rawWidth.W))))
    when (io.wen) { shadow(io.waddr) := writeWord }
    if (ecc) {
      val (observed, _, observedUncorrectable) = SECDED.decode(shadow(io.observeAddr), dataWidth)
      io.observedData := observed
      io.observedError := observedUncorrectable
    } else {
      io.observedData := shadow(io.observeAddr)
      io.observedError := false.B
    }
  } else {
    io.observedData := 0.U
    io.observedError := false.B
  }
}

package anserl2

import anserl2.utils.SRAM
import chisel3._
import chisel3.util._

/**
  * Single-ported line store with the documented two-step read latency:
  * request at s3, SRAM read register at s4, line data at s5. The backing
  * array is the standalone SyncReadMem-based SRAM wrapper; with ecc=true
  * every line is stored SECDED-encoded, uncorrectable read faults surface
  * on io.error in the s5 cycle, and correctable faults are fixed silently.
  * The MCP2 timing contract is unchanged. Observed data/error are a debug-only
  * view enabled by CacheParams.debugObservation and are zero otherwise.
  */
class DataStorage(p: CacheParams, ecc: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val en = Input(Bool())
    val req = Input(Valid(new DSRequest(p)))
    val wdata = Input(new DSBlock(p))
    val rdata = Output(new DSBlock(p))
    val error = Output(Bool())
    val observeSet = Input(UInt(p.setBits.W))
    val observeWay = Input(UInt(p.wayBits.W))
    val observed = Output(new DSBlock(p))
    val observedError = Output(Bool())
  })

  val array = Module(new SRAM(p.sets * p.ways, p.lineBits, ecc,
    debug = p.debugObservation))
  array.io.ren := io.en && io.req.valid && !io.req.bits.wen
  array.io.raddr := Cat(io.req.bits.set, io.req.bits.way)
  array.io.wen := io.en && io.req.valid && io.req.bits.wen
  array.io.waddr := Cat(io.req.bits.set, io.req.bits.way)
  array.io.wdata := io.wdata.asUInt
  array.io.flip.valid := false.B
  array.io.flip.bits.addr := 0.U
  array.io.flip.bits.bit := 0.U
  array.io.observeAddr := Cat(io.observeSet, io.observeWay)
  io.observed := array.io.observedData.asTypeOf(new DSBlock(p))
  io.observedError := array.io.observedError

  // s4 register: the SRAM presents the (optionally ECC-corrected) word one
  // cycle after the request; capturing it here lands the data at s5.
  val read_q = RegNext(array.io.rdata, 0.U)
  io.rdata := read_q.asTypeOf(new DSBlock(p))
  io.error := RegNext(array.io.error, false.B)

  assert(!(io.en && RegNext(io.en, false.B)), "DataStorage MCP2 requests overlap")
  assert(!(RegNext(io.en && io.req.valid, false.B) &&
    io.req.bits.asUInt =/= RegNext(io.req.bits.asUInt, 0.U)), "DataStorage request was not held")
}

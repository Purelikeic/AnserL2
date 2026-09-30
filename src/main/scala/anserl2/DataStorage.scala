package anserl2

import chisel3._
import chisel3.util._

/** Single-ported line store with the documented two-step read latency. */
class DataStorage(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val en = Input(Bool())
    val req = Input(Valid(new DSRequest(p)))
    val wdata = Input(new DSBlock(p))
    val rdata = Output(new DSBlock(p))
    val error = Output(Bool())
  })

  val memory = RegInit(VecInit(Seq.fill(p.sets * p.ways)(0.U.asTypeOf(new DSBlock(p)))))
  val request_q = RegInit(0.U.asTypeOf(new DSRequest(p)))
  val read_q = RegInit(0.U.asTypeOf(new DSBlock(p)))
  val read_valid_q = RegInit(false.B)
  val rdata_q = RegInit(0.U.asTypeOf(new DSBlock(p)))
  val error_q = RegInit(false.B)

  val index = Cat(io.req.bits.set, io.req.bits.way)
  when (io.en && io.req.valid) {
    request_q := io.req.bits
    when (io.req.bits.wen) {
      memory(index) := io.wdata
    }.otherwise {
      read_q := memory(index)
    }
  }
  read_valid_q := io.en && io.req.valid && !io.req.bits.wen
  rdata_q := read_q
  error_q := false.B

  io.rdata := rdata_q
  io.error := error_q && read_valid_q

  // MCP2 is a one-request-at-a-time interface. Violations are checked in RTL
  // simulation without changing the storage behavior.
  assert(!(io.en && RegNext(io.en, false.B)), "DataStorage MCP2 requests overlap")
  assert(!(RegNext(io.en && io.req.valid, false.B) &&
    io.req.bits.asUInt =/= RegNext(io.req.bits.asUInt, 0.U)), "DataStorage request was not held")
}

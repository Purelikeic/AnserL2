package anserl2

import chisel3._
import chisel3.util._

class RefillBuffer(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val read = Input(Valid(new MSHRBufRead(p)))
    val resp = Output(Valid(new DSBlock(p)))
    val w = Input(Valid(new MSHRBufWrite(p)))
  })

  val memory = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U.asTypeOf(new DSBlock(p)))))
  val resp_q = RegInit(0.U.asTypeOf(new DSBlock(p)))
  val resp_valid_q = RegInit(false.B)

  when (io.w.valid) {
    for (beat <- 0 until p.beatCount) {
      when (io.w.bits.beatMask(beat)) {
        memory(io.w.bits.id).data(beat) := io.w.bits.data.data(beat)
      }
    }
  }
  when (io.read.valid) {
    resp_q := memory(io.read.bits.id)
  }
  resp_valid_q := io.read.valid
  io.resp.valid := resp_valid_q
  io.resp.bits := resp_q

  assert(!(io.w.valid && io.w.bits.beatMask === 0.U), "RefillBuffer write has no beat")
}

class WriteBackBuffer(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val read = Input(Valid(new WBBRead(p)))
    val resp = Output(Valid(new DSBlock(p)))
    val wRxDat = Input(Valid(new WBBWrite(p)))
    val wVictim = Input(Valid(new WBBWrite(p)))
    val wNested = Input(Valid(new WBBWrite(p)))
  })

  val memory = RegInit(VecInit(Seq.fill(p.wbbEntries)(0.U.asTypeOf(new DSBlock(p)))))
  val resp_q = RegInit(0.U.asTypeOf(new DSBlock(p)))
  val resp_valid_q = RegInit(false.B)

  val writeValid = io.wNested.valid || io.wRxDat.valid || io.wVictim.valid
  val writeBits = Wire(new WBBWrite(p))
  writeBits := Mux(io.wNested.valid, io.wNested.bits,
    Mux(io.wRxDat.valid, io.wRxDat.bits, io.wVictim.bits))

  when (writeValid) {
    for (beat <- 0 until p.beatCount) {
      when (writeBits.beatMask(beat)) {
        memory(writeBits.id).data(beat) := writeBits.data.data(beat)
      }
    }
  }
  when (io.read.valid) {
    resp_q := memory(io.read.bits.id)
  }
  resp_valid_q := io.read.valid
  io.resp.valid := resp_valid_q
  io.resp.bits := resp_q

  when (io.wNested.valid && io.wRxDat.valid) {
    assert(io.wNested.bits.id =/= io.wRxDat.bits.id,
      "WriteBackBuffer nested and RX data collide")
  }
  assert(!(writeValid && writeBits.beatMask === 0.U), "WriteBackBuffer write has no beat")
}

package anserl2

import chisel3._
import chisel3.util._

class CHIRXDAT(d: ChiParams) extends Module {
  val io = IO(new Bundle {
    val dat = Flipped(Decoupled(new CHIDownstreamData(d)))
    val data = Output(Valid(new CHIDownstreamData(d)))
  })

  io.dat.ready := true.B
  io.data.valid := io.dat.valid && io.dat.ready
  io.data.bits := io.dat.bits
}

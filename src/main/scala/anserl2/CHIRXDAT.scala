package anserl2

import chisel3._
import chisel3.util._

class CHIRXDAT(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val dat = Flipped(Decoupled(new CHIDownstreamData(c)))
    val data = Output(Valid(new CHIDownstreamData(c)))
  })

  io.dat.ready := true.B
  io.data.valid := io.dat.valid && io.dat.ready
  io.data.bits := io.dat.bits
}

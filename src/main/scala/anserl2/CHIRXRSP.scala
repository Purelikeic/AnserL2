package anserl2

import chisel3._
import chisel3.util._

class CHIRXRSP(d: ChiParams) extends Module {
  val io = IO(new Bundle {
    val rsp = Flipped(Decoupled(new CHIDownstreamResp(d)))
    val resp = Output(Valid(new CHIDownstreamResp(d)))
  })

  io.rsp.ready := true.B
  io.resp.valid := io.rsp.valid && io.rsp.ready
  io.resp.bits := io.rsp.bits
}

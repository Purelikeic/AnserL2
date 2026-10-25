package anserl2

import chisel3._
import chisel3.util._

class CHIRXRSP(d: ChiParams) extends Module {
  val io = IO(new Bundle {
    val rsp = Flipped(Decoupled(new CHIDownstreamResp(d)))
    val resp = Output(Valid(new CHIDownstreamResp(d)))
  })

  val supported = io.rsp.bits.opcode === DownstreamResponseOpcode.RespSepData ||
    io.rsp.bits.opcode === DownstreamResponseOpcode.Comp ||
    io.rsp.bits.opcode === DownstreamResponseOpcode.CompDBIDResp ||
    io.rsp.bits.opcode === DownstreamResponseOpcode.RetryAck ||
    io.rsp.bits.opcode === DownstreamResponseOpcode.PCrdGrant
  assert(!io.rsp.valid || supported,
    "unsupported cacheable downstream RSP opcode; use CompDBIDResp for victim DBID")
  io.rsp.ready := true.B
  io.resp.valid := io.rsp.valid && io.rsp.ready
  io.resp.bits := io.rsp.bits
}

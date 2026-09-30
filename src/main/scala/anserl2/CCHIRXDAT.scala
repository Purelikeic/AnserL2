package anserl2

import chisel3._
import chisel3.util._

class CCHIRXDAT(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val dat = Flipped(Decoupled(new CCHIRXDATFlit(c)))
    val dataResp = Output(Valid(new CCHIDataResp(c)))
  })

  io.dat.ready := true.B
  io.dataResp.valid := io.dat.valid && io.dat.ready
  io.dataResp.bits.srcID := io.dat.bits.srcID
  io.dataResp.bits.txnID := io.dat.bits.txnID
  io.dataResp.bits.opcode := io.dat.bits.opcode
  io.dataResp.bits.dataID := io.dat.bits.dataID
  io.dataResp.bits.data := io.dat.bits.data
  io.dataResp.bits.respErr := io.dat.bits.respErr
  io.dataResp.bits.resp := io.dat.bits.resp

  val supported = io.dat.bits.opcode === CompactChiOpcode.Dat.NonCopyBackWrData ||
    io.dat.bits.opcode === CompactChiOpcode.Dat.CopyBackWrData ||
    io.dat.bits.opcode === CompactChiOpcode.Dat.SnpRespData
  assert(!io.dat.valid || supported, "unsupported upstream DAT opcode")
}

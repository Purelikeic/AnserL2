package anserl2

import chisel3._
import chisel3.util._

/** Reserves WriteBackBuffer IDs for upstream WriteBackFull transactions. */
class WriteBackCtl(c: CompactChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val taskIn = Flipped(Decoupled(new TaskBundle(p)))
    val taskOut = Decoupled(new TaskBundle(p))
    val dataResp = Input(Valid(new CCHIDataResp(c)))
    val writeBack = Output(Valid(new WBBWrite(p)))
  })

  val validReg = RegInit(VecInit(Seq.fill(p.wbbReserved)(false.B)))
  val maskReg = RegInit(VecInit(Seq.fill(p.wbbReserved)(0.U(p.beatCount.W))))
  val isWbf = io.taskIn.bits.opcode === InternalOpcode.WriteBackFull
  val freeMask = VecInit(validReg.map(!_)).asUInt
  val hasFree = freeMask.orR
  val slot = PriorityEncoder(freeMask)
  val absoluteId = p.mshrCount.U + slot

  io.taskOut.valid := io.taskIn.valid && (!isWbf || hasFree)
  io.taskOut.bits := io.taskIn.bits
  io.taskOut.bits.dbID := Mux(isWbf, absoluteId, io.taskIn.bits.dbID)
  io.taskIn.ready := io.taskOut.ready && (!isWbf || hasFree)

  when (io.taskIn.fire && isWbf) {
    validReg(slot) := true.B
    maskReg(slot) := 0.U
  }

  val dataIdValid = io.dataResp.bits.dataID < p.beatCount.U
  val dataIdInPool = io.dataResp.bits.txnID >= p.mshrCount.U &&
    io.dataResp.bits.txnID < (p.mshrCount + p.wbbReserved).U
  val poolSlotBits = math.max(1, log2Ceil(p.wbbReserved))
  val poolSlot = (io.dataResp.bits.txnID - p.mshrCount.U)(poolSlotBits - 1, 0)
  val dataMatch = io.dataResp.valid && dataIdValid && dataIdInPool && validReg(poolSlot)
  val beatMask = UIntToOH(io.dataResp.bits.dataID, p.beatCount)

  io.writeBack.valid := dataMatch
  io.writeBack.bits.id := io.dataResp.bits.txnID(p.wbbBits - 1, 0)
  io.writeBack.bits.beatMask := beatMask
  for (beat <- 0 until p.beatCount) {
    io.writeBack.bits.data.data(beat) := io.dataResp.bits.data
  }

  when (dataMatch) {
    maskReg(poolSlot) := maskReg(poolSlot) | beatMask
  }
  assert(!(io.dataResp.valid && io.dataResp.bits.opcode === CompactChiOpcode.Dat.CopyBackWrData &&
    !dataMatch), "CopyBackWrData does not match a reserved WriteBackFull DBID")
}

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
    val drainTask = Decoupled(new TaskBundle(p))
    val drainDone = Input(Valid(UInt(p.wbbBits.W)))
    val info = Output(Vec(p.wbbReserved, Valid(new WBBInfo(p))))
  })

  val validReg = RegInit(VecInit(Seq.fill(p.wbbReserved)(false.B)))
  val maskReg = RegInit(VecInit(Seq.fill(p.wbbReserved)(0.U(p.beatCount.W))))
  val taskReg = RegInit(VecInit(Seq.fill(p.wbbReserved)(0.U.asTypeOf(new TaskBundle(p)))))
  val drainSentReg = RegInit(VecInit(Seq.fill(p.wbbReserved)(false.B)))
  val poolSlotBits = math.max(1, log2Ceil(p.wbbReserved))
  val isWbf = io.taskIn.bits.opcode === InternalOpcode.WriteBackFull
  // A slot released by this cycle's drainDone is immediately reusable:
  // allocation wins over the release (Plan Task 7).
  val doneInRange = io.drainDone.bits >= p.mshrCount.U &&
    io.drainDone.bits < (p.mshrCount + p.wbbReserved).U
  val doneSlot = (io.drainDone.bits - p.mshrCount.U)(poolSlotBits - 1, 0)
  val releasing = io.drainDone.valid && doneInRange
  val freeMask = VecInit((0 until p.wbbReserved).map(i =>
    !validReg(i) || releasing && doneSlot === i.U)).asUInt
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
    taskReg(slot) := io.taskIn.bits
    taskReg(slot).dbID := absoluteId
    drainSentReg(slot) := false.B
  }

  val dataIdValid = io.dataResp.bits.dataID < p.beatCount.U
  val dataIdInPool = io.dataResp.bits.txnID >= p.mshrCount.U &&
    io.dataResp.bits.txnID < (p.mshrCount + p.wbbReserved).U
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

  val fullMask = Fill(p.beatCount, 1.U(1.W))
  val drainCandidates = VecInit((0 until p.wbbReserved).map(i =>
    validReg(i) && maskReg(i) === fullMask && !drainSentReg(i)))
  val drainValid = drainCandidates.asUInt.orR
  val drainSlot = PriorityEncoder(drainCandidates)
  io.drainTask.valid := drainValid
  io.drainTask.bits := taskReg(drainSlot)
  io.drainTask.bits.mshrTask := true.B
  io.drainTask.bits.drainWriteBack := true.B
  io.drainTask.bits.writeBackId := p.mshrCount.U + drainSlot
  when (io.drainTask.fire) {
    drainSentReg(drainSlot) := true.B
  }

  val reallocating = io.taskIn.fire && isWbf && slot === doneSlot
  when (io.drainDone.valid && doneInRange && !reallocating) {
    validReg(doneSlot) := false.B
    maskReg(doneSlot) := 0.U
    drainSentReg(doneSlot) := false.B
  }
  assert(!(io.dataResp.valid && io.dataResp.bits.opcode === CompactChiOpcode.Dat.CopyBackWrData &&
    !dataMatch), "CopyBackWrData does not match a reserved WriteBackFull DBID")

  // Live contexts block downstream Snoops for their address until the data
  // is drained into DataStorage: before the drain the WriteBackBuffer holds
  // the latest copy and DataStorage is stale (Snoop-data-source invariant).
  for ((port, i) <- io.info.zipWithIndex) {
    port.valid := validReg(i)
    port.bits.valid := validReg(i)
    port.bits.set := taskReg(i).set
    port.bits.tag := taskReg(i).tag
  }
}

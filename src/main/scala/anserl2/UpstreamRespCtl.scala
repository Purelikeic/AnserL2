package anserl2

import chisel3._
import chisel3.util._

/** Allocates and retires Compact CHI response DBIDs independently of MSHRs. */
class UpstreamRespCtl(c: CompactChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val rspIn = Flipped(Decoupled(new TaskBundle(p)))
    val rspOut = Decoupled(new TaskBundle(p))
    val datIn = Flipped(Decoupled(new TaskWithData(p)))
    val datOut = Decoupled(new TaskWithData(p))
    val compAck = Input(Valid(new CCHICompAck(c)))
    val block = Output(Bool())
  })

  val validReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val srcReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(c.upstreamNodeIdBits.W))))
  val txnReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(c.txnIdBits.W))))

  val releaseValid = io.compAck.valid && io.compAck.bits.txnID < p.mshrCount.U
  val releaseId = io.compAck.bits.txnID(p.mshrBits - 1, 0)
  val freeMask = VecInit((0 until p.mshrCount).map(i => !validReg(i) ||
    (releaseValid && releaseId === i.U))).asUInt
  val hasFree = freeMask.orR
  val allocId = PriorityEncoder(freeMask)

  def needsAck(opcode: UInt): Bool = opcode === InternalOpcode.ReadShared ||
    opcode === InternalOpcode.ReadUnique || opcode === InternalOpcode.MakeUnique

  val chooseRsp = io.rspIn.valid
  val chooseDat = !chooseRsp && io.datIn.valid
  val chooseNeedsAck = Mux(chooseRsp, needsAck(io.rspIn.bits.opcode),
    Mux(chooseDat, needsAck(io.datIn.bits.task.opcode), false.B))
  val canAccept = !chooseNeedsAck || hasFree
  io.block := !hasFree

  io.rspIn.ready := chooseRsp && canAccept && io.rspOut.ready
  io.datIn.ready := !chooseRsp && chooseDat && canAccept && io.datOut.ready
  io.rspOut.valid := chooseRsp && canAccept
  io.datOut.valid := !chooseRsp && chooseDat && canAccept
  io.rspOut.bits := io.rspIn.bits
  io.datOut.bits := io.datIn.bits
  when (chooseNeedsAck) {
    when (chooseRsp) {
      io.rspOut.bits.dbID := allocId
    }.otherwise {
      io.datOut.bits.task.dbID := allocId
    }
  }.otherwise {
    io.rspOut.bits.dbID := 0.U
    io.datOut.bits.task.dbID := 0.U
  }

  val allocFire = (io.rspIn.fire || io.datIn.fire) && chooseNeedsAck
  val allocSrc = Mux(chooseRsp, io.rspIn.bits.srcID, io.datIn.bits.task.srcID)
  val allocTxn = Mux(chooseRsp, io.rspIn.bits.txnID, io.datIn.bits.task.txnID)
  when (releaseValid) {
    validReg(releaseId) := false.B
  }
  when (allocFire) {
    validReg(allocId) := true.B
    srcReg(allocId) := allocSrc
    txnReg(allocId) := allocTxn
  }

  when (io.compAck.valid) {
    assert(releaseValid && validReg(releaseId), "CompAck does not match a live response context")
    assert(srcReg(releaseId) === io.compAck.bits.srcID,
      "CompAck source does not match response context")
  }
}

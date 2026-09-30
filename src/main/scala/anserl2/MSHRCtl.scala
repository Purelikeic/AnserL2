package anserl2

import chisel3._
import chisel3.util._

/** MSHR allocation table and the address/way information broadcast to ingress logic. */
class MSHRCtl(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val mshrAlloc_s3 = Flipped(Valid(new MSHRRequest(p)))
    val mshrAllocPtr = Output(UInt(p.mshrBits.W))
    val free = Input(Vec(p.mshrCount, Bool()))
    val msInfo = Output(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
    val count = Output(UInt(Widths.index(p.mshrCount + 1).W))
  })

  val validReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val taskReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U.asTypeOf(new TaskBundle(p)))))
  val dirReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U.asTypeOf(new DirResult(p)))))

  val available = VecInit((0 until p.mshrCount).map(i => !validReg(i) || io.free(i)))
  val hasAvailable = available.asUInt.orR
  val allocPtr = PriorityEncoder(available)
  io.mshrAllocPtr := allocPtr

  when (io.mshrAlloc_s3.valid && hasAvailable) {
    validReg(allocPtr) := true.B
    taskReg(allocPtr) := io.mshrAlloc_s3.bits.task
    dirReg(allocPtr) := io.mshrAlloc_s3.bits.dirResult
  }
  for (i <- 0 until p.mshrCount) {
    when (io.free(i) && !(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U)) {
      validReg(i) := false.B
    }
  }

  for (i <- 0 until p.mshrCount) {
    io.msInfo(i).valid := validReg(i) ||
      (io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U)
    io.msInfo(i).bits.valid := io.msInfo(i).valid
    io.msInfo(i).bits.set := Mux(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U,
      io.mshrAlloc_s3.bits.task.set, taskReg(i).set)
    io.msInfo(i).bits.way := Mux(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U,
      io.mshrAlloc_s3.bits.dirResult.way, dirReg(i).way)
    io.msInfo(i).bits.tag := Mux(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U,
      io.mshrAlloc_s3.bits.task.tag, taskReg(i).tag)
    io.msInfo(i).bits.meta := Mux(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U,
      io.mshrAlloc_s3.bits.dirResult.meta, dirReg(i).meta)
    io.msInfo(i).bits.dirHit := Mux(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U,
      io.mshrAlloc_s3.bits.dirResult.hit, dirReg(i).hit)
    io.msInfo(i).bits.blockRefill := Mux(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U,
      !io.mshrAlloc_s3.bits.dirResult.hit, !dirReg(i).hit)
    io.msInfo(i).bits.willFree := io.free(i)
    io.msInfo(i).bits.aliasTask := false.B
    io.msInfo(i).bits.isPrefetch := Mux(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U,
      io.mshrAlloc_s3.bits.task.fromL2pft, taskReg(i).fromL2pft)
    io.msInfo(i).bits.mergeA := false.B
    io.msInfo(i).bits.wGrantFirst := true.B
    io.msInfo(i).bits.wReleaseAck := true.B
    io.msInfo(i).bits.wReplResp := true.B
    io.msInfo(i).bits.wRsnoopAckLast := true.B
    io.msInfo(i).bits.sRelease := true.B
    io.msInfo(i).bits.sCmoResp := true.B
    io.msInfo(i).bits.sCmoMetaW := true.B
    io.msInfo(i).bits.replaceData := false.B
    io.msInfo(i).bits.releaseToClean := false.B
  }

  val validCount = PopCount(validReg)
  io.count := validCount
  assert(!(io.mshrAlloc_s3.valid && !hasAvailable), "MSHR allocation without capacity")
}

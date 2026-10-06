package anserl2

import chisel3._
import chisel3.util._

/** Generates one internal MakeInvalid task per set and way. */
class FlushCtl(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val flush = Input(Bool())
    val task = Decoupled(new TaskBundle(p))
    val lineDone = Input(Bool())
    val snpBlock = Input(Bool())
    val done = Output(Bool())
  })

  val active = RegInit(false.B)
  val waiting = RegInit(false.B)
  val doneReg = RegInit(false.B)
  val set = RegInit(0.U(p.setBits.W))
  val way = RegInit(0.U(p.wayBits.W))

  when (!io.flush) {
    active := false.B
    waiting := false.B
    doneReg := false.B
    set := 0.U
    way := 0.U
  }.elsewhen (!active && !doneReg) {
    active := true.B
  }

  // MainPipe doc 4.9: a per-line Flush task must not enter the pipeline
  // while a downstream Snoop task is in flight, so the two never interleave
  // on the same set.
  io.task.valid := active && !waiting && !io.snpBlock
  io.task.bits := 0.U.asTypeOf(new TaskBundle(p))
  io.task.bits.channel := TaskChannel.Req
  io.task.bits.opcode := InternalOpcode.MakeInvalid
  io.task.bits.set := set
  io.task.bits.cmoAll := true.B
  io.task.bits.cmoWay := way
  io.task.bits.wayMask := Fill(p.ways, 1.U(1.W))
  when (io.task.fire) {
    waiting := true.B
  }

  when (active && waiting && io.lineDone) {
    waiting := false.B
    when (way === (p.ways - 1).U) {
      way := 0.U
      when (set === (p.sets - 1).U) {
        active := false.B
        doneReg := true.B
      }.otherwise {
        set := set + 1.U
      }
    }.otherwise {
      way := way + 1.U
    }
  }
  io.done := doneReg
}

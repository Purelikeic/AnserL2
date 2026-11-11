package anserl2

import anserl2.debug.ChiselDB
import chisel3._
import circt.stage.ChiselStage

class ChiselDBTestEntry extends Bundle {
  val delta = SInt(12.W)
  val payload = UInt(128.W)
  val metadata = new Bundle {
    val tag = UInt(8.W)
    val flags = Vec(2, Bool())
  }
}

/** Small actual-SV/DPI test: observe accepted transfers without feeding control. */
class ChiselDBHarness extends Module {
  val io = IO(new Bundle {
    val valid = Input(Bool())
    val allow = Input(Bool())
    val delta = Input(SInt(12.W))
    val payload = Input(UInt(128.W))
    val flags = Input(Vec(2, Bool()))
    val accepted = Output(UInt(32.W))
  })
  val count = RegInit(0.U(32.W))
  when(io.valid && io.allow) { count := count + 1.U }
  io.accepted := count
  val row = Wire(new ChiselDBTestEntry)
  row.delta := io.delta
  row.payload := io.payload
  row.metadata.tag := count
  row.metadata.flags := io.flags
  val first = ChiselDB.createTable("Accepted", new ChiselDBTestEntry, basicDB = true)
  first.log(row, io.valid && io.allow, "requester's 'accepted'", clock, reset)
  val second = ChiselDB.createTable("Mirror", new ChiselDBTestEntry, basicDB = true)
  second.log(row, io.valid && io.allow, "mirror", clock, reset)
}

object EmitChiselDBHarness extends App {
  ChiselDB.init(!args.contains("--disabled"))
  val target = args(0)
  ChiselStage.emitSystemVerilog(new ChiselDBHarness,
    Array.empty[String], Array("--disable-all-randomization", "--split-verilog", s"-o=$target"))
  ChiselDB.writeFiles(target)
  ChiselDB.init(false)
}

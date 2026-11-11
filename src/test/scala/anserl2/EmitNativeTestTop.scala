package anserl2

import anserl2.compactchi._

import anserl2.debug.{ChiselDB, FileRegisters}
import anserl2.debug.chiron.{CLog, CLogB}
import circt.stage.ChiselStage

/** Current native runner profile, including the real E.b Home-side link. */
object EmitNativeTestTop extends App {
  val target = args.headOption.getOrElse("build/native-rtl")
  ChiselDB.init(true)
  CLogB.init(args.contains("--clog"), Seq(1 -> CLog.NodeTypeRNF,
    8 -> CLog.NodeTypeHNF, 12 -> CLog.NodeTypeRNF))
  ChiselStage.emitSystemVerilog(new NativeTestTop(
    CompactChiParams(tagAliasBits = 1), ChiParams(),
    CacheParams(debugObservation = true, storageClockGated = false)),
    Array.empty[String], Array("--disable-all-randomization", "--disable-annotation-unknown", "--split-verilog", s"-o=$target"))
  ChiselDB.addToFileRegisters
  FileRegisters.write(target)
  ChiselDB.init(false); CLogB.init(false)
}

package anserl2

import anserl2.compactchi._

import anserl2.debug.{ChiselDB, FileRegisters}
import anserl2.debug.chiron.{CLog, CLogB}
import circt.stage.ChiselStage

/** Current native runner profile, including the real E.b Home-side link. */
object EmitNativeTestTop extends App {
  val target = args.headOption.getOrElse("build/native-rtl")
  require(args.drop(1).forall(Set("--clog", "--no-pbop")), "unknown native elaboration option")
  val pbopEnabled = !args.contains("--no-pbop")
  val p = CacheParams(debugObservation = true, storageClockGated = false)
  val prefetchConfig = if (pbopEnabled) prefetch.PrefetchConfig()
    else prefetch.PrefetchConfig(pbop = None)
  ChiselDB.init(true)
  CLogB.init(args.contains("--clog"), Seq(1 -> CLog.NodeTypeRNF,
    8 -> CLog.NodeTypeHNF, 12 -> CLog.NodeTypeRNF))
  ChiselStage.emitSystemVerilog(new NativeTestTop(
    CompactChiParams(tagAliasBits = 1), ChiParams(), p, prefetchConfig),
    Array.empty[String], Array("--disable-all-randomization", "--disable-annotation-unknown", "--split-verilog", s"-o=$target"))
  ChiselDB.addToFileRegisters
  FileRegisters.write(target)
  java.nio.file.Files.writeString(java.nio.file.Paths.get(target, "native-profile.json"),
    s"""{"pbopEnabled":$pbopEnabled,"slices":${p.sliceCount},"mshrsPerSlice":${p.mshrCount},"wbbReservedPerSlice":${p.wbbReserved},"mshrBits":${p.mshrBits},"mmioEntries":${p.mmioBridgeSize}}\n""")
  ChiselDB.init(false); CLogB.init(false)
}

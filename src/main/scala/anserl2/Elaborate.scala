package anserl2

import circt.stage.ChiselStage
import anserl2.debug.ChiselDB

/** Top-level elaboration entry point. Emits SystemVerilog for the
  * four-slice L2Cache with the documented default geometry. */
object Elaborate extends App {
  private val defaultTargetDir = "/Users/pure/Projects/work/AnserL2/build"
  // Integration checkers scan these views; production RTL leaves them disabled.
  private val debugObservation = args.contains("--debug-observation")
  private val chiselDbEnabled = args.contains("--chiseldb")
  ChiselDB.init(chiselDbEnabled)
  private val stageArgs = args.filterNot(arg => arg == "--debug-observation" || arg == "--chiseldb")
  private val targetArgs =
    if (stageArgs.contains("--target-dir")) stageArgs
    else stageArgs ++ Array("--target-dir", defaultTargetDir)

  ChiselStage.emitSystemVerilogFile(
    new L2Cache(CompactChiParams(tagAliasBits = 1), ChiParams(),
      CacheParams(debugObservation = debugObservation, storageClockGated = true)),
    targetArgs,
    firtoolOpts = Array("-disable-all-randomization", "-strip-debug-info",
      // Accept legacy Chisel Enum metadata emitted by this standalone design.
      // (including Enum annotations) when using a newer native firtool.
      "--disable-annotation-unknown")
  )
  private val targetDir = stageArgs.sliding(2).collectFirst {
    case Array("--target-dir", value) => value
  }.getOrElse(defaultTargetDir)
  ChiselDB.writeFiles(targetDir)
}

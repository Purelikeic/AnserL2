package anserl2

import circt.stage.ChiselStage

/** Top-level elaboration entry point. Emits SystemVerilog for the
  * four-slice L2Cache with the documented default geometry. */
object Elaborate extends App {
  private val defaultTargetDir = "/Users/pure/Projects/work/AnserL2/build"
  // Integration checkers scan these views; production RTL leaves them disabled.
  private val debugObservation = args.contains("--debug-observation")
  private val stageArgs = args.filterNot(_ == "--debug-observation")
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
}

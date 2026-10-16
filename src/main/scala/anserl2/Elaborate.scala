package anserl2

import circt.stage.ChiselStage

/** Top-level elaboration entry point. Emits SystemVerilog for the
  * four-slice L2Cache with the documented default geometry. */
object Elaborate extends App {
  private val defaultTargetDir = "/Users/pure/Projects/work/AnserL2/build"
  private val targetArgs =
    if (args.contains("--target-dir")) args
    else args ++ Array("--target-dir", defaultTargetDir)

  ChiselStage.emitSystemVerilogFile(
    new L2Cache(CompactChiParams(), ChiParams(), CacheParams()),
    targetArgs,
    firtoolOpts = Array("-disable-all-randomization", "-strip-debug-info",
      // Accept legacy Chisel Enum metadata emitted by this standalone design.
      // (including Enum annotations) when using a newer native firtool.
      "--disable-annotation-unknown")
  )
}

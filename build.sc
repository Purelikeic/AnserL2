import mill._
import scalalib._
import $ivy.`org.chipsalliance::chisel:6.7.0`

val workspace = os.Path(sys.env("MILL_WORKSPACE_ROOT"))
val compactChiSources = workspace / "src/main/scala/anserl2/compactchi"

/** Reusable protocol library: no dependency on the L2 implementation. */
object compactChi extends ScalaModule {
  override def scalaVersion = T("2.13.15")
  override def sources = T.sources(compactChiSources)
  override def ivyDeps = Agg(ivy"org.chipsalliance::chisel:6.7.0")
  override def scalacPluginIvyDeps = T { Agg(ivy"org.chipsalliance:::chisel-plugin:6.7.0") }
  override def scalacOptions = T { Seq("-deprecation", "-feature", "-language:reflectiveCalls") }
}

object tlCompactChi extends ScalaModule {
  override def scalaVersion = T("2.13.15")
  override def moduleDeps = Seq(compactChi)
  override def sources = T.sources(workspace / "core-integration/tlcompactchi/src/main/scala")
  override def scalacPluginIvyDeps = T { Agg(ivy"org.chipsalliance:::chisel-plugin:6.7.0") }
  override def scalacOptions = T { Seq("-language:reflectiveCalls") }
}

object anserL2 extends SbtModule {
  override def scalaVersion = T("2.13.15")
  override def millSourcePath = workspace
  override def moduleDeps = Seq(compactChi)
  override def sources = T.sources {
    os.walk(workspace / "src/main/scala").filter(path =>
      os.isFile(path) && path.ext == "scala" && !path.startsWith(compactChiSources))
      .map(PathRef(_))
  }
  override def ivyDeps = Agg(ivy"org.chipsalliance::chisel:6.7.0")
  override def scalacPluginIvyDeps = T { Agg(ivy"org.chipsalliance:::chisel-plugin:6.7.0") }
  override def scalacOptions = T { Seq("-deprecation", "-feature", "-language:reflectiveCalls") }

  object test extends SbtTests with TestModule.ScalaTest {
    override def moduleDeps = super.moduleDeps ++ Seq(tlCompactChi)
    override def millSourcePath = workspace
    override def ivyDeps = Agg(
      ivy"org.chipsalliance::chisel:6.7.0",
      ivy"edu.berkeley.cs::chiseltest:6.0.0"
    )
    override def scalacPluginIvyDeps = T { Agg(ivy"org.chipsalliance:::chisel-plugin:6.7.0") }
    override def scalacOptions = T { Seq("-language:reflectiveCalls") }
  }
}

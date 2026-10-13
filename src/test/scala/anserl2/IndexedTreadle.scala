package anserl2

import treadle2.DataStorePlugInAnnotation
import treadle2.executable.{Assigner, DataStore, DataStorePlugin, ExecutionEngine, Symbol}
import scala.collection.mutable.ArrayBuffer
import chisel3.Module
import chiseltest.ChiselScalatestTester
import org.scalatest.TestSuite

/** Apply the test-only indexed schedule without changing a suite's stimulus. */
private[anserl2] trait IndexedTreadleTester extends ChiselScalatestTester { this: TestSuite =>
  override def test[T <: Module](dutGen: => T): TestBuilder[T] =
    super.test(dutGen).withAnnotations(Seq(IndexedTreadle.annotation))
}

/** Test-only workaround for ChiselTest 6.0.0's bundled Treadle scheduler.
  * Scheduler.executeAssigners indexes combinationalAssigns.toSeq; ArrayBuffer's
  * immutable Seq conversion is a List, so that loop takes quadratic time.
  * Supply a Vector snapshot instead, retaining every assigner and its order.
  * No RTL, evaluator, dependency jar or cached build file is replaced.
  */
private[anserl2] object IndexedTreadle {
  private class IndexedAssigners(original: ArrayBuffer[Assigner]) extends ArrayBuffer[Assigner] {
    this ++= original
    override def toSeq: Seq[Assigner] = iterator.toVector
  }

  val annotation: DataStorePlugInAnnotation = DataStorePlugInAnnotation("indexed-test-schedule", engine => {
    val original = engine.scheduler.combinationalAssigns
    val indexed = new IndexedAssigners(original)
    require(indexed.iterator.zip(original.iterator).forall { case (a, b) => a eq b })
    engine.scheduler.combinationalAssigns = indexed
    new DataStorePlugin {
      val executionEngine: ExecutionEngine = engine
      val dataStore: DataStore = engine.dataStore
      // The supported plugin factory supplies the initialization hook only;
      // no per-assignment plugin remains enabled during simulation.
      override def setEnabled(enabled: Boolean): Unit = super.setEnabled(false)
      def run(symbol: Symbol, offset: Int, previousValue: BigInt): Unit = ()
    }
  })
}

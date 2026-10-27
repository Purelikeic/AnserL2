/** *************************************************************************************
  * CoupledL2 tl2chi Bundle.scala compatibility definitions.
  * Only the diplomacy/config base is replaced by AnserL2 local bundles.
  *************************************************************************************
  */
package anserl2.chi

import anserl2._
import chisel3._

class PipeStatusWithCHI(p: CacheParams) extends Bundle {
  val valid = Bool()
  val channel = UInt(2.W)
  val mshrTask = Bool()
  val txTarget = UInt(TxTarget.width.W)
}
class TXBlockBundle extends Bundle {
  val blockMSHRReqEntrance = Bool()
  def apply() = 0.U.asTypeOf(this)
}
class TXDATBlockBundle extends TXBlockBundle {
  val blockSnpReqEntrance = Bool()
  override def apply() = 0.U.asTypeOf(this)
}

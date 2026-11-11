package anserl2.chi

import anserl2._
import chisel3._

class TXBlockBundle extends Bundle {
  val blockMSHRReqEntrance = Bool()
  def apply() = 0.U.asTypeOf(this)
}
class TXDATBlockBundle extends TXBlockBundle {
  val blockSnpReqEntrance = Bool()
  override def apply() = 0.U.asTypeOf(this)
}

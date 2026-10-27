/** *************************************************************************************
  * Copyright (c) 2020-2021 Institute of Computing Technology, Chinese Academy of Sciences
  * Copyright (c) 2020-2021 Peng Cheng Laboratory
  *
  * XiangShan is licensed under Mulan PSL v2.
  * Source: CoupledL2/src/main/scala/coupledL2/tl2chi/chi/NetworkLayer.scala.
  * The local SAM row is the standalone equivalent of CoupledL2 AddressSet.
  * *************************************************************************************
  */

package anserl2.chi

import anserl2.{Sam, SamEntry}
import chisel3._
import chisel3.util._

class SAM(entries: Seq[SamEntry]) {
  def check(x: UInt): Bool = if (entries.isEmpty) true.B else Cat(entries.map { e =>
    (x & (~e.mask.U(x.getWidth.W)).asUInt) === e.base.U(x.getWidth.W)
  }).orR

  def lookup(x: UInt, default: UInt): UInt = Sam.lookup(entries, x, default)
}

object SAM {
  def apply(entries: Seq[SamEntry]): SAM = new SAM(entries)
  def apply(entry: SamEntry): SAM = new SAM(Seq(entry))
}

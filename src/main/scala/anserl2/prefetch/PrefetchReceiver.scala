package anserl2.prefetch

import anserl2.{CacheParams, PrefetchReq}
import chisel3._
import chisel3.util._

/** Prefetch address emitted by an upstream L1D prefetcher.
  * The address is already physical; translation is outside this interface. */
class L1PrefetchReq extends Bundle {
  val addr = UInt(64.W)
  val source = UInt(2.W)
  val traceTag = Bool()
}

/** Converts the L1D Valid address interface into the L2 prefetch request shape.
  * CoupledL2's receiver is intentionally a thin adapter: the producer holds
  * Valid while the Decoupled request is blocked. No TLB or learner is hidden
  * here. */
class PrefetchReceiver(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val enable = Input(Bool())
    val in = Flipped(Valid(new L1PrefetchReq))
    val out = Decoupled(new PrefetchReq(p))
  })

  io.out.valid := io.enable && io.in.valid
  io.out.bits := 0.U.asTypeOf(new PrefetchReq(p))
  io.out.bits.address := Cat(io.in.bits.addr(p.addrBits - 1, p.lineOffsetBits),
    0.U(p.lineOffsetBits.W))
  io.out.bits.unique := false.B
  io.out.bits.source := io.in.bits.source
  io.out.bits.traceTag := io.in.bits.traceTag
}

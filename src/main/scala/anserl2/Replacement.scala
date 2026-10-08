package anserl2

import chisel3._
import chisel3.util._

/** CPL2 StaticRRIP/BRRIP transition convention. Request type bits encode
  * {reused, release, prefetch, refill}; both policies use two-bit RRPVs. */
object DRRIP {
  def next(state: Vec[UInt], way: UInt, hit: Bool, invalid: Bool,
    bimodal: Bool, requestType: UInt): Vec[UInt] = {
    val result = Wire(Vec(state.length, UInt(2.W)))
    val age = 3.U(2.W) - state(way)
    val demand = (requestType(2, 0) === 0.U && hit) ||
      requestType(2, 0) === 1.U || requestType === 12.U
    val prefetchRefill = requestType(2, 0) === 3.U
    val coldRelease = requestType === 4.U || requestType(2, 0) === 6.U
    for (i <- state.indices) {
      result(i) := Mux(way === i.U,
        Mux(demand, 0.U, Mux(prefetchRefill, 1.U,
          Mux(coldRelease, Mux(bimodal, 3.U, 2.U), state(i)))),
        Mux(hit || invalid, state(i), state(i) + age))
    }
    result
  }

  def leaders(set: UInt, setBits: Int): (Bool, Bool) = {
    if (setBits < 2) (true.B, false.B)
    else {
      val boundary = setBits - (setBits >> 1) - 1
      val upper = set(setBits - 1, boundary)
      val lower = set(boundary, 0)
      (upper === lower, upper === ~lower)
    }
  }
}

package anserl2.utils

import chisel3._
import chisel3.util._

/** XSCache utils/Replacer.scala request bits; Compact classification is done by Directory. */
object ReplacementRequest {
  def apply(reused: Bool, release: Bool, prefetch: Bool, refill: Bool): UInt =
    Cat(reused, release, prefetch, refill)
}

/** CPL2 Directory.scala origin write: use the old bit for this access, then write hit.
  * A refill miss starts first-use; any eligible hit marks reuse (including a release). */
object OriginTracking {
  def next(origin: Vec[Bool], way: UInt, hit: Bool): Vec[Bool] = {
    val result = WireDefault(origin)
    result(way) := hit
    result
  }
}

private object RRIP {
  /** XSCache StaticRRIP/BRRIP: two-bit arithmetic, selected-victim aging.
    * BRRIP's random insertion is commented out in the reference; only cold
    * release insertion differs. Invalid insertion and hits do not age peers. */
  def next(state: Vec[UInt], way: UInt, hit: Bool, invalid: Bool,
    coldInsertion: UInt, request: UInt): Vec[UInt] = {
    val result = Wire(Vec(state.length, UInt(2.W)))
    val age = 3.U(2.W) - state(way)
    val demand = (request(2, 0) === 0.U && hit) ||
      request(2, 0) === 1.U || request === 12.U
    val prefetchRefill = request(2, 0) === 3.U
    val coldRelease = request === 4.U || request(2, 0) === 6.U
    for (i <- state.indices) {
      result(i) := Mux(way === i.U,
        Mux(demand, 0.U, Mux(prefetchRefill, 1.U,
          Mux(coldRelease, coldInsertion, state(i)))),
        Mux(hit || invalid, state(i), state(i) + age))
    }
    result
  }
}

object StaticRRIP {
  def next(state: Vec[UInt], way: UInt, hit: Bool, invalid: Bool, request: UInt): Vec[UInt] =
    RRIP.next(state, way, hit, invalid, 2.U(2.W), request)
}

object BRRIP {
  def next(state: Vec[UInt], way: UInt, hit: Bool, invalid: Bool, request: UInt): Vec[UInt] =
    RRIP.next(state, way, hit, invalid, 3.U(2.W), request)
}

object DRRIP {
  def next(state: Vec[UInt], way: UInt, hit: Bool, invalid: Bool,
    bimodal: Bool, request: UInt): Vec[UInt] =
    Mux(bimodal, BRRIP.next(state, way, hit, invalid, request),
      StaticRRIP.next(state, way, hit, invalid, request))

  /** CPL2 Directory.scala complementary selection, including the overlapping
    * boundary bit. Chisel zero-extends unequal halves before comparison.
    * Tiny test geometries keep the existing all-SRRIP fallback. */
  def leaders(set: UInt, setBits: Int): (Bool, Bool) = {
    if (setBits < 2) (true.B, false.B)
    else {
      val boundary = setBits - (setBits >> 1) - 1
      val upper = set(setBits - 1, boundary)
      val lower = set(boundary, 0)
      (upper === lower, upper === ~lower)
    }
  }

  /** CPL2 Directory PSEL: count leader refill misses, even a retry, independently
    * of the successful RRPV write. The caller excludes an already reserved replay. */
  def nextPsel(psel: UInt, srripLeader: Bool, brripLeader: Bool, refillMiss: Bool): UInt =
    Mux(refillMiss && srripLeader && psel =/= 1023.U, psel + 1.U,
      Mux(refillMiss && brripLeader && psel =/= 0.U, psel - 1.U, psel))
}

/** Set-dueling control; policy selection uses PSEL before this cycle's update. */
class DRRIP(setBits: Int) extends Module {
  val io = IO(new Bundle {
    val set = Input(UInt((setBits max 1).W))
    val refillMiss = Input(Bool())
    val bimodal = Output(Bool())
    val psel = Output(UInt(10.W))
  })
  val psel = RegInit(512.U(10.W))
  val (srripLeader, brripLeader) = DRRIP.leaders(io.set, setBits)
  io.bimodal := !srripLeader && (brripLeader || psel(9))
  io.psel := psel
  psel := DRRIP.nextPsel(psel, srripLeader, brripLeader, io.refillMiss)
}

object ReplacementWay {
  /** XSCache maximal-RRPV/lowest-way tie; CPL2 Directory invalid preference and
    * busy-way exclusion. AnserL2 also honors the request wayMask (CPL2's TODO).
    * An invalid cache entry is preferred, whereas a disallowed/busy way is excluded. */
  def select(state: Vec[UInt], wayMask: UInt, occupied: UInt, invalid: UInt): (Bool, UInt) = {
    val allowed = wayMask & ~occupied
    val invalidAllowed = invalid & allowed
    val eligible = VecInit(state.indices.map(i => Mux(allowed(i), state(i), 0.U)))
    val maximum = eligible.reduce((a, b) => Mux(a >= b, a, b))
    val candidates = VecInit(state.indices.map(i => allowed(i) && state(i) === maximum)).asUInt
    val way = Mux(invalidAllowed.orR, PriorityEncoder(invalidAllowed),
      Mux(allowed.orR, PriorityEncoder(candidates), 0.U))
    (allowed.orR, way)
  }
}

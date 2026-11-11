package anserl2.prefetch

import anserl2.utils._
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

// Kept under this suite name to match the owner's focused acceptance command.
class ReplacementVectorProbe extends Module {
  val io = IO(new Bundle {
    val state = Input(Vec(4, UInt(2.W)))
    val way = Input(UInt(2.W))
    val hit = Input(Bool())
    val invalid = Input(Bool())
    val request = Input(UInt(4.W))
    val brrip = Input(Bool())
    val mask = Input(UInt(4.W))
    val occupied = Input(UInt(4.W))
    val invalidWays = Input(UInt(4.W))
    val srripNext = Output(Vec(4, UInt(2.W)))
    val brripNext = Output(Vec(4, UInt(2.W)))
    val next = Output(Vec(4, UInt(2.W)))
    val candidateValid = Output(Bool())
    val candidate = Output(UInt(2.W))
  })
  io.srripNext := StaticRRIP.next(io.state, io.way, io.hit, io.invalid, io.request)
  io.brripNext := BRRIP.next(io.state, io.way, io.hit, io.invalid, io.request)
  io.next := DRRIP.next(io.state, io.way, io.hit, io.invalid, io.brrip, io.request)
  val (valid, way) = ReplacementWay.select(io.state, io.mask, io.occupied, io.invalidWays)
  io.candidateValid := valid
  io.candidate := way
}

class OriginVectorProbe extends Module {
  val io = IO(new Bundle {
    val update = Input(Bool())
    val way = Input(UInt(2.W))
    val hit = Input(Bool())
    val release = Input(Bool())
    val prefetch = Input(Bool())
    val refill = Input(Bool())
    val origin = Output(Vec(4, Bool()))
    val request = Output(UInt(4.W))
  })
  val origin = RegInit(VecInit(Seq.fill(4)(false.B)))
  io.origin := origin
  io.request := ReplacementRequest(origin(io.way), io.release, io.prefetch, io.refill)
  when (io.update) { origin := OriginTracking.next(origin, io.way, io.hit) }
}

class LeaderVectorProbe(bits: Int) extends Module {
  val io = IO(new Bundle {
    val set = Input(UInt((bits max 1).W))
    val srrip = Output(Bool())
    val brrip = Output(Bool())
  })
  val (srrip, brrip) = DRRIP.leaders(io.set, bits)
  io.srrip := srrip
  io.brrip := brrip
}

/** Independent host vectors derived from XSCache Replacer and CPL2 Directory.
  * Expected values never use DUT replacement helpers or internal state. */
class ReplacementPackageSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "match explicit XSCache insertion promotion release and aging vectors" in {
    test(new ReplacementVectorProbe) { dut =>
      // request, hit, expected touched RRPV under SRRIP and BRRIP.
      // The unchanged touched value is 2. Includes every four-bit encoding.
      val rows = Seq(
        (0, true, 0, 0), (0, false, 2, 2), (1, false, 0, 0),
        (2, true, 2, 2), (3, false, 1, 1), (4, true, 2, 3),
        (5, false, 2, 2), (6, true, 2, 3), (7, false, 2, 2),
        (8, true, 0, 0), (9, false, 0, 0), (10, true, 2, 2),
        (11, false, 1, 1), (12, true, 0, 0), (13, false, 2, 2),
        (14, true, 2, 3), (15, false, 2, 2))
      for ((req, hit, sr, br) <- rows; invalid <- Seq(false, true); bimodal <- Seq(false, true)) {
        Seq(0, 1, 2, 1).zipWithIndex.foreach { case (x, i) => dut.io.state(i).poke(x.U) }
        dut.io.way.poke(2.U)
        dut.io.hit.poke(hit.B)
        dut.io.invalid.poke(invalid.B)
        dut.io.request.poke(req.U)
        dut.io.brrip.poke(bimodal.B)
        val peers = if (hit || invalid) Seq(0, 1, 2, 1) else Seq(1, 2, 2, 2)
        for (i <- 0 until 4) {
          dut.io.srripNext(i).expect((if (i == 2) sr else peers(i)).U)
          dut.io.brripNext(i).expect((if (i == 2) br else peers(i)).U)
          dut.io.next(i).expect((if (i == 2) { if (bimodal) br else sr } else peers(i)).U)
        }
      }
      // Independent vectors retained from the narrower replacement smoke:
      // alternate touched ways and saturated peers exercise two-bit wraparound.
      val alternate = Seq(
        (3, false, false, 1, false, Seq(0, 1, 2, 0)),
        (3, false, false, 3, false, Seq(0, 1, 2, 1)),
        (1, true, false, 4, false, Seq(0, 2, 2, 3)),
        (1, true, false, 4, true, Seq(0, 3, 2, 3)),
        (1, true, false, 12, true, Seq(0, 0, 2, 3)),
        (1, true, false, 2, true, Seq(0, 1, 2, 3)),
        (1, false, false, 1, true, Seq(2, 0, 0, 1)),
        (1, false, true, 1, true, Seq(0, 0, 2, 3)))
      for ((way, hit, invalid, req, bimodal, expected) <- alternate) {
        Seq(0, 1, 2, 3).zipWithIndex.foreach { case (x, i) => dut.io.state(i).poke(x.U) }
        dut.io.way.poke(way.U); dut.io.hit.poke(hit.B); dut.io.invalid.poke(invalid.B)
        dut.io.request.poke(req.U); dut.io.brrip.poke(bimodal.B)
        expected.zipWithIndex.foreach { case (x, i) => dut.io.next(i).expect(x.U) }
      }
    }
  }

  it should "select only eligible ways preferring invalid entries then maximum RRPV" in {
    test(new ReplacementVectorProbe) { dut =>
      for (state <- Seq(Seq(0, 1, 2, 3), Seq(3, 3, 3, 3), Seq(3, 0, 2, 1));
           mask <- 0 until 16; occupied <- 0 until 16; invalid <- Seq(0, 1, 6, 15)) {
        state.zipWithIndex.foreach { case (x, i) => dut.io.state(i).poke(x.U) }
        dut.io.mask.poke(mask.U)
        dut.io.occupied.poke(occupied.U)
        dut.io.invalidWays.poke(invalid.U)
        val allowed = (0 until 4).filter(i => (mask & (1 << i)) != 0 && (occupied & (1 << i)) == 0)
        val empty = allowed.filter(i => (invalid & (1 << i)) != 0)
        val expected = if (empty.nonEmpty) empty.head else if (allowed.nonEmpty)
          allowed.sortBy(i => (-state(i), i)).head else 0
        dut.io.candidateValid.expect(allowed.nonEmpty.B)
        dut.io.candidate.expect(expected.U)
      }
    }
  }

  it should "use old origin for a release and track reuse only on accepted updates" in {
    test(new OriginVectorProbe) { dut =>
      // way, update, hit, release, prefetch, refill, expected request before update.
      val rows = Seq(
        (0, true, false, false, false, true, 1),
        (0, true, true, true, false, false, 4),
        (0, true, true, true, false, false, 12),
        (1, true, false, false, true, true, 3),
        (1, true, true, true, true, false, 6),
        (1, true, true, true, true, false, 14),
        (0, false, false, false, false, true, 9), // rejected/reserved replay: no write
        (0, true, false, false, false, true, 9), // fresh miss clears previous reuse
        (0, false, true, true, false, false, 4))
      val expected = Array.fill(4)(false)
      for ((way, update, hit, release, prefetch, refill, request) <- rows) {
        dut.io.way.poke(way.U)
        dut.io.update.poke(update.B)
        dut.io.hit.poke(hit.B)
        dut.io.release.poke(release.B)
        dut.io.prefetch.poke(prefetch.B)
        dut.io.refill.poke(refill.B)
        dut.io.request.expect(request.U)
        dut.clock.step()
        if (update) expected(way) = hit
        expected.zipWithIndex.foreach { case (x, i) => dut.io.origin(i).expect(x.B) }
      }
    }
  }

  it should "match complementary leaders across CPL2 geometries including overlapping bits" in {
    for (bits <- Seq(0, 1, 2, 4, 7, 8, 9)) {
      test(new LeaderVectorProbe(bits)) { dut =>
        for (set <- 0 until (1 << bits)) {
          dut.io.set.poke(set.U)
          val boundary = bits - bits / 2 - 1
          val lowerMask = if (bits < 2) 0 else (1 << (boundary + 1)) - 1
          val low = set & lowerMask
          val high = if (bits < 2) 0 else set >> boundary
          val sr = bits < 2 || high == low
          val br = bits >= 2 && high == (low ^ lowerMask)
          dut.io.srrip.expect(sr.B)
          dut.io.brrip.expect(br.B)
        }
      }
    }
  }

  it should "update PSEL on leader refill misses at the clock edge and saturate" in {
    test(new DRRIP(7)) { dut =>
      var expected = 512
      dut.io.refillMiss.poke(false.B)
      dut.io.set.poke(24.U) // follower: threshold initially selects BRRIP
      dut.io.psel.expect(512.U)
      dut.io.bimodal.expect(true.B)
      // No event represents a hit, ordinary miss, or reserved replay; a fresh
      // retry refill miss is an event, just as in CPL2 Directory (not replacerWen).
      for ((set, event) <- Seq((0, false), (71, false), (24, true))) {
        dut.io.set.poke(set.U)
        dut.io.refillMiss.poke(event.B)
        dut.clock.step()
        dut.io.psel.expect(expected.U)
      }
      for (_ <- 0 until 514) {
        dut.io.set.poke(71.U) // BRRIP leader is fixed regardless of PSEL
        dut.io.refillMiss.poke(true.B)
        dut.io.psel.expect(expected.U)
        dut.io.bimodal.expect(true.B)
        dut.clock.step()
        expected = (expected - 1) max 0
        dut.io.psel.expect(expected.U)
        dut.io.set.poke(24.U)
        dut.io.bimodal.expect((expected >= 512).B)
      }
      for (_ <- 0 until 1025) {
        dut.io.set.poke(0.U)
        dut.io.bimodal.expect(false.B)
        dut.io.psel.expect(expected.U)
        dut.clock.step()
        expected = (expected + 1) min 1023
        dut.io.psel.expect(expected.U)
        dut.io.set.poke(24.U)
        dut.io.bimodal.expect((expected >= 512).B)
      }
    }
  }
}

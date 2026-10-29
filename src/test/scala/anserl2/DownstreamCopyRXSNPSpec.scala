package anserl2

import anserl2.chi.{CHISNP, RXSNP}
import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

/** Exercise the production ingress with a newly appearing same-address MSHR.
  * No cache core or production controller is changed by this harness.
  */
class DownstreamRXSNPBoundaryHarness extends Module {
  private val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4, wbbReserved = 2)
  private val d = ChiParams()
  val io = IO(new Bundle {
    val snp = Flipped(Decoupled(new CHISNP(d)))
    val task = Decoupled(new TaskBundle(p))
    val conflict = Input(Bool())
    val queued = Output(UInt(2.W))
  })
  val ingress = Module(new RXSNP(d, p))
  ingress.io.rxsnp <> io.snp
  io.task <> ingress.io.task
  io.queued := ingress.io.queued
  ingress.io.msInfo := 0.U.asTypeOf(ingress.io.msInfo)
  ingress.io.wbbInfo := 0.U.asTypeOf(ingress.io.wbbInfo)
  // CoupledL2@101b795 RXSNP reqBlockSnpMask: a matching request with
  // w_grantfirst && blockRefill blocks the queued snoop.
  ingress.io.msInfo(0).valid := io.conflict
  ingress.io.msInfo(0).bits.tag := CacheAddress.tag("h4000".U(p.addrBits.W), p)
  ingress.io.msInfo(0).bits.set := CacheAddress.set("h4000".U(p.addrBits.W), p)
  ingress.io.msInfo(0).bits.wGrantFirst := true.B
  ingress.io.msInfo(0).bits.blockRefill := true.B
}

/** Minimal witness of the reference's queue/output handshake equations only.
  * Source: CoupledL2@101b795, tl2chi/RXSNP.scala, lines 37-40 and 112-115.
  * `stall` is the output of the reference conflict masks. This is not a full
  * copied controller and does not establish reference integration correctness.
  */
class ReferenceRXSNPHandshakeWitness extends Module {
  val io = IO(new Bundle {
    val rxsnp = Flipped(Decoupled(UInt(8.W)))
    val task = Decoupled(UInt(8.W))
    val stall = Input(Bool())
  })
  val rxsnp = Wire(io.rxsnp.cloneType)
  val queue = Module(new Queue(io.rxsnp.bits.cloneType, 2, flow = false))
  rxsnp <> queue.io.deq
  queue.io.enq <> io.rxsnp
  val stall = io.stall
  io.task.valid := rxsnp.valid && !stall
  io.task.bits := rxsnp.bits
  rxsnp.ready := io.task.ready && !stall
}

class DownstreamCopyRXSNPSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def offer(dut: DownstreamRXSNPBoundaryHarness): Unit = {
    dut.io.conflict.poke(false.B)
    dut.io.task.ready.poke(false.B)
    dut.io.snp.valid.poke(true.B)
    // SPEC: IHI0050E.b §13.10.17, Table 13-15: SnpShared = 0x01.
    dut.io.snp.bits.opcode.poke(0x01.U)
    dut.io.snp.bits.addr.poke((BigInt(0x4000) >> 3).U)
    dut.io.snp.bits.srcID.poke(8.U)
    dut.io.snp.bits.txnID.poke(37.U)
    dut.io.snp.bits.fwdNID.poke(0.U)
    dut.io.snp.bits.fwdTxnID.poke(0.U)
    dut.io.snp.bits.retToSrc.poke(false.B)
    dut.io.snp.bits.traceTag.poke(false.B)
    dut.io.snp.bits.ns.poke(false.B)
    dut.io.snp.bits.doNotGoToSD.poke(false.B)
    dut.io.snp.ready.expect(true.B)
    dut.clock.step()
    dut.io.snp.valid.poke(false.B)
    dut.io.task.valid.expect(true.B)
    dut.io.task.bits.txnID.expect(37.U)
    dut.clock.step() // The offered task is still awaiting its first handshake.
  }

  it should "keep an offered task valid when a matching MSHR conflict appears" in {
    // Task requirement 4, an internal Decoupled contract. CHI E.b does not
    // specify this Scala valid/ready interface; no CHI stability clause is claimed.
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      offer(dut)
      dut.io.conflict.poke(true.B)
      for (_ <- 0 until 3) {
        dut.io.task.valid.expect(true.B)
        dut.io.task.bits.txnID.expect(37.U)
        dut.clock.step()
      }
    }
  }

  it should "deliver one accepted snoop exactly once across a newly appearing conflict" in {
    // The reference queue dequeues exactly on its task handshake. The expected
    // one-for-one accounting follows that contract, not the current held logic.
    // SPEC: IHI0050E.b §14.2.1: an issued L-Credit guarantees flit acceptance;
    // this internal test covers delivery after the flit has entered RXSNP.
    test(new DownstreamRXSNPBoundaryHarness) { dut =>
      offer(dut)
      var deliveries = 0
      dut.io.conflict.poke(true.B)
      dut.io.task.ready.poke(true.B)
      if (dut.io.task.valid.peek().litToBoolean) deliveries += 1
      dut.clock.step()
      dut.io.conflict.poke(false.B)
      for (_ <- 0 until 4) {
        if (dut.io.task.valid.peek().litToBoolean) {
          dut.io.task.bits.txnID.expect(37.U)
          deliveries += 1
        }
        dut.clock.step()
      }
      dut.io.queued.expect(0.U)
      withClue("one input handshake must produce one task handshake: ") {
        deliveries shouldBe 1
      }
    }
  }

  it should "demonstrate reference valid withdrawal when stall rises before handshake" in {
    // Reference characterization, not a claim that task valid withdrawal meets
    // task requirement 4. The contradictory requirement is the copy blocker.
    test(new ReferenceRXSNPHandshakeWitness) { dut =>
      dut.io.rxsnp.valid.poke(true.B)
      dut.io.rxsnp.bits.poke(37.U)
      dut.io.task.ready.poke(false.B)
      dut.io.stall.poke(false.B)
      dut.clock.step()
      dut.io.rxsnp.valid.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.expect(37.U)
      dut.clock.step()
      dut.io.stall.poke(true.B)
      dut.io.task.valid.expect(false.B)
      dut.clock.step()
      dut.io.stall.poke(false.B)
      dut.io.task.valid.expect(true.B)
      dut.io.task.bits.expect(37.U)
    }
  }
}

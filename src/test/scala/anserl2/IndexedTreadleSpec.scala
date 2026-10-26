package anserl2

import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable.ArrayBuffer

private class ScheduleProbe extends Module {
  val io = IO(new Bundle {
    val enable = Input(Bool())
    val addr = Input(UInt(3.W))
    val value = Input(UInt(16.W))
    val count = Output(UInt(16.W))
    val asyncRead = Output(UInt(16.W))
    val syncRead = Output(UInt(16.W))
    val mixed = Output(UInt(16.W))
  })
  val count = RegInit(0.U(16.W))
  val words = RegInit(VecInit(Seq.fill(8)(0.U(16.W))))
  val memory = SyncReadMem(8, UInt(16.W))
  when (io.enable) {
    count := count + 1.U
    words(io.addr) := io.value
    memory.write(io.addr, io.value)
  }
  val read = memory.read(io.addr, !io.enable)
  io.count := count
  io.asyncRead := words(io.addr)
  io.syncRead := read
  io.mixed := (io.asyncRead ^ count) + io.value
  assert(count <= 64.U)
}

class IndexedTreadleSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "retain Treadle evaluation order and register/memory results" taggedAs(SlowTest) in {
    def run(indexed: Boolean): Seq[(BigInt, BigInt, BigInt, BigInt)] = {
      val snapshots = ArrayBuffer.empty[(BigInt, BigInt, BigInt, BigInt)]
      val annotations = if (indexed) Seq(IndexedTreadle.annotation) else Seq.empty
      test(new ScheduleProbe).withAnnotations(annotations) { dut =>
        dut.io.enable.poke(false.B)
        dut.io.addr.poke(0.U)
        dut.io.value.poke(0.U)
        dut.clock.step()
        for (i <- 0 until 8) {
          dut.io.enable.poke(true.B)
          dut.io.addr.poke(i.U)
          dut.io.value.poke((100 + i * 17).U)
          dut.clock.step()
        }
        for (i <- 0 until 24) {
          dut.io.enable.poke(false.B)
          dut.io.addr.poke((i % 8).U)
          dut.io.value.poke((i * 31).U)
          // Demand a complete combinational evaluation before the clock.
          dut.io.asyncRead.expect((100 + (i % 8) * 17).U)
          dut.io.count.expect(8.U)
          dut.clock.step()
          dut.io.syncRead.expect((100 + (i % 8) * 17).U)
          snapshots += ((dut.io.count.peek().litValue, dut.io.asyncRead.peek().litValue,
            dut.io.syncRead.peek().litValue, dut.io.mixed.peek().litValue))
        }
      }
      snapshots.toSeq
    }
    val reference = run(indexed = false)
    run(indexed = true) shouldBe reference
  }
}

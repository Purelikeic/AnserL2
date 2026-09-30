package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class MainPipeSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def init(dut: MainPipe, p: CacheParams): Unit = {
    dut.io.taskFromArb_s2.valid.poke(false.B)
    dut.io.dirResp_s3.valid.poke(false.B)
    dut.io.replResp_s3.valid.poke(false.B)
    dut.io.cchiTXRSPTask.ready.poke(true.B)
    dut.io.cchiTXDATTask.ready.poke(true.B)
  }

  private def drive(dut: MainPipe, opcode: UInt, hit: Boolean): Unit = {
    dut.io.taskFromArb_s2.valid.poke(true.B)
    dut.io.taskFromArb_s2.bits.opcode.poke(opcode)
    dut.io.taskFromArb_s2.bits.set.poke(1.U)
    dut.io.taskFromArb_s2.bits.mshrTask.poke(false.B)
    dut.io.dirResp_s3.valid.poke(true.B)
    dut.io.dirResp_s3.bits.hit.poke(hit.B)
    dut.io.dirResp_s3.bits.set.poke(1.U)
    dut.io.dirResp_s3.bits.way.poke(1.U)
    dut.io.dirResp_s3.bits.error.poke(false.B)
  }

  it should "allocate an MSHR for a miss" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadShared, hit = false)
      dut.io.mshrAlloc_s3.valid.expect(true.B)
      dut.io.dsReq_s3.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(false.B)
    }
  }

  it should "start a DataStorage read for a local read hit" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.ReadOnce, hit = true)
      dut.io.mshrAlloc_s3.valid.expect(false.B)
      dut.io.dsReq_s3.valid.expect(true.B)
      dut.io.dsReq_s3.bits.way.expect(1.U)
    }
  }

  it should "emit a local completion for Evict" in {
    val p = CacheParams(sets = 4, ways = 2, lineBytes = 64, beatBytes = 32)
    test(new MainPipe(p)) { dut =>
      init(dut, p)
      drive(dut, InternalOpcode.Evict, hit = false)
      dut.io.mshrAlloc_s3.valid.expect(false.B)
      dut.io.cchiTXRSPTask.valid.expect(true.B)
      dut.io.cchiTXRSPTask.bits.opcode.expect(InternalOpcode.Evict)
    }
  }
}

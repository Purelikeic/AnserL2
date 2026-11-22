package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class UpstreamRespCtlSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "reuse a released DBID atomically with allocation winning" in {
    val c = CompactChiParams(tagAliasBits = 1)
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new UpstreamRespCtl(c, p)) { dut =>
      dut.io.rspIn.valid.poke(true.B)
      dut.io.rspIn.bits.opcode.poke(InternalOpcode.MakeUnique)
      dut.io.rspIn.bits.srcID.poke(3.U)
      dut.io.rspOut.ready.poke(true.B)
      dut.io.datIn.valid.poke(false.B)
      dut.io.datOut.ready.poke(true.B)
      dut.io.compAck.valid.poke(false.B)
      for (id <- 0 until 2) {
        dut.io.rspIn.bits.txnID.poke((10 + id).U)
        dut.io.rspIn.bits.set.poke(id.U)
        dut.io.rspOut.bits.dbID.expect(id.U)
        dut.clock.step()
      }
      dut.io.block.expect(true.B)
      dut.io.rspOut.valid.expect(false.B)
      dut.io.compAck.valid.poke(true.B)
      dut.io.compAck.bits.txnID.poke(0.U)
      dut.io.compAck.bits.srcID.poke(3.U)
      dut.io.rspIn.bits.txnID.poke(20.U)
      dut.io.rspIn.bits.srcID.poke(4.U)
      dut.io.rspIn.bits.tag.poke(123.U)
      dut.io.rspOut.valid.expect(true.B)
      dut.io.rspOut.bits.dbID.expect(0.U)
      dut.clock.step()
      dut.io.compAck.valid.poke(false.B)
      dut.io.rspIn.valid.poke(false.B)
      dut.io.info(0).valid.expect(true.B)
      dut.io.info(0).bits.tag.expect(123.U)
      dut.io.block.expect(true.B)
      dut.io.compAck.valid.poke(true.B)
      dut.io.compAck.bits.srcID.poke(4.U)
      dut.clock.step()
      dut.io.compAck.valid.poke(false.B)
      dut.io.info(0).valid.expect(false.B)
      dut.io.freeCount.expect(1.U)
    }
  }

  it should "retain a stalled DAT selection and DBID across other context releases" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new UpstreamRespCtl(CompactChiParams(tagAliasBits = 1), p)) { dut =>
      dut.io.compAck.valid.poke(false.B)
      dut.io.rspIn.valid.poke(true.B)
      dut.io.rspIn.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.rspIn.bits.srcID.poke(3.U)
      dut.io.rspOut.ready.poke(true.B)
      dut.io.datIn.valid.poke(false.B)
      dut.io.datOut.ready.poke(false.B)
      dut.clock.step() // DBID 0 belongs to the prior response
      dut.io.rspIn.valid.poke(false.B)
      dut.io.datIn.valid.poke(true.B)
      dut.io.datIn.bits.task.opcode.poke(InternalOpcode.ReadShared)
      dut.io.datIn.bits.task.srcID.poke(5.U)
      dut.io.datIn.bits.task.txnID.poke(77.U)
      dut.io.datIn.bits.data.data(0).poke(123.U)
      dut.io.datOut.bits.task.dbID.expect(1.U)
      dut.clock.step()
      dut.io.rspIn.valid.poke(true.B) // new higher-priority producer cannot replace stalled DAT
      dut.io.compAck.valid.poke(true.B)
      dut.io.compAck.bits.txnID.poke(0.U)
      dut.io.compAck.bits.srcID.poke(3.U)
      dut.clock.step()
      dut.io.compAck.valid.poke(false.B)
      for (_ <- 0 until 6) {
        dut.io.rspIn.ready.expect(false.B)
        dut.io.rspOut.valid.expect(false.B)
        dut.io.datOut.valid.expect(true.B)
        dut.io.datOut.bits.task.dbID.expect(1.U)
        dut.io.datOut.bits.task.txnID.expect(77.U)
        dut.io.datOut.bits.data.data(0).expect(123.U)
        dut.clock.step()
      }
      dut.io.datOut.ready.poke(true.B)
      dut.clock.step()
      dut.io.datIn.valid.poke(false.B)
      dut.io.info(1).valid.expect(true.B)
      dut.io.rspOut.bits.dbID.expect(0.U)
    }
  }

  it should "allocate a response DBID and retire it on CompAck" in {
    val c = CompactChiParams(tagAliasBits = 1)
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new UpstreamRespCtl(c, p)) { dut =>
      dut.io.rspIn.valid.poke(true.B)
      dut.io.rspIn.bits.opcode.poke(InternalOpcode.ReadShared)
      dut.io.rspIn.bits.srcID.poke(3.U)
      dut.io.rspIn.bits.txnID.poke(9.U)
      dut.io.rspOut.ready.poke(true.B)
      dut.io.datIn.valid.poke(false.B)
      dut.io.datOut.ready.poke(true.B)
      dut.io.compAck.valid.poke(false.B)
      dut.io.rspOut.valid.expect(true.B)
      dut.io.rspOut.bits.dbID.expect(0.U)
      dut.io.info(0).valid.expect(false.B)
      dut.clock.step()
      dut.io.info(0).valid.expect(true.B)
      dut.io.rspIn.valid.poke(false.B)
      dut.io.compAck.valid.poke(true.B)
      dut.io.compAck.bits.srcID.poke(3.U)
      dut.io.compAck.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.compAck.valid.poke(false.B)
      dut.io.info(0).valid.expect(false.B)
      dut.io.rspIn.valid.expect(false.B)
    }
  }

  it should "preserve a WriteBackFull DBID owned by WriteBackCtl" in {
    val c = CompactChiParams(tagAliasBits = 1)
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new UpstreamRespCtl(c, p)) { dut =>
      dut.io.rspIn.valid.poke(true.B)
      dut.io.rspIn.bits.opcode.poke(InternalOpcode.WriteBackFull)
      dut.io.rspIn.bits.dbID.poke(5.U)
      dut.io.rspIn.bits.srcID.poke(3.U)
      dut.io.rspIn.bits.txnID.poke(9.U)
      dut.io.rspOut.ready.poke(true.B)
      dut.io.datIn.valid.poke(false.B)
      dut.io.datOut.ready.poke(true.B)
      dut.io.compAck.valid.poke(false.B)
      dut.io.rspOut.valid.expect(true.B)
      dut.io.rspOut.bits.dbID.expect(5.U)
    }
  }

  it should "reuse one response DBID across early and final refill data" in {
    val c = CompactChiParams(tagAliasBits = 1)
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new UpstreamRespCtl(c, p)) { dut =>
      dut.io.rspIn.valid.poke(false.B)
      dut.io.rspOut.ready.poke(true.B)
      dut.io.datIn.valid.poke(true.B)
      dut.io.datOut.ready.poke(true.B)
      dut.io.datIn.bits.task.opcode.poke(InternalOpcode.ReadUnique)
      dut.io.datIn.bits.task.mshrTask.poke(true.B)
      dut.io.datIn.bits.task.mshrId.poke(0.U)
      dut.io.datIn.bits.task.srcID.poke(3.U)
      dut.io.datIn.bits.task.txnID.poke(10.U)
      dut.io.datIn.bits.task.partialData.poke(true.B)
      dut.io.datOut.bits.task.dbID.expect(0.U)
      dut.clock.step()

      dut.io.datIn.bits.task.partialData.poke(false.B)
      dut.io.datOut.valid.expect(true.B)
      dut.io.datOut.bits.task.dbID.expect(0.U)
      dut.io.info(0).valid.expect(true.B)
      dut.clock.step()
      dut.io.datIn.valid.poke(false.B)
      dut.io.compAck.valid.poke(true.B)
      dut.io.compAck.bits.srcID.poke(3.U)
      dut.io.compAck.bits.txnID.poke(0.U)
      dut.clock.step()
      dut.io.compAck.valid.poke(false.B)
      dut.io.info(0).valid.expect(false.B)
    }
  }

  it should "send read data while the response queue stalls a DBID allocation" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2)
    test(new UpstreamRespCtl(CompactChiParams(tagAliasBits = 1), p)) { dut =>
      dut.io.compAck.valid.poke(false.B)
      dut.io.rspIn.valid.poke(true.B)
      dut.io.rspIn.bits.opcode.poke(InternalOpcode.MakeUnique)
      dut.io.rspIn.bits.txnID.poke(9.U)
      dut.io.rspOut.ready.poke(false.B)
      dut.io.datIn.valid.poke(true.B)
      dut.io.datIn.bits.task.opcode.poke(InternalOpcode.ReadOnce)
      dut.io.datIn.bits.task.txnID.poke(11.U)
      dut.io.datOut.ready.poke(true.B)
      dut.io.datOut.valid.expect(true.B)
      dut.io.datOut.bits.task.dbID.expect(0.U)
      dut.io.datIn.ready.expect(true.B)
      dut.io.rspOut.valid.expect(true.B)
      dut.io.rspOut.bits.dbID.expect(0.U)
      dut.clock.step()
      dut.io.datIn.valid.poke(false.B)
      dut.io.held.expect(true.B)
      dut.io.freeCount.expect(2.U)
      dut.io.rspOut.bits.txnID.expect(9.U)
      dut.io.rspOut.bits.dbID.expect(0.U)
      dut.io.rspOut.ready.poke(true.B)
      dut.clock.step()
      dut.io.info(0).valid.expect(true.B)
    }
  }

  it should "pass a non-acknowledged Evict without consuming context" in {
    val c = CompactChiParams(tagAliasBits = 1)
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2)
    test(new UpstreamRespCtl(c, p)) { dut =>
      dut.io.rspIn.valid.poke(true.B)
      dut.io.rspIn.bits.opcode.poke(InternalOpcode.Evict)
      dut.io.rspOut.ready.poke(true.B)
      dut.io.datIn.valid.poke(false.B)
      dut.io.datOut.ready.poke(true.B)
      dut.io.compAck.valid.poke(false.B)
      dut.io.rspOut.valid.expect(true.B)
      dut.io.rspOut.bits.dbID.expect(0.U)
    }
  }
}

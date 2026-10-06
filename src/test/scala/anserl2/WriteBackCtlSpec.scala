package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class WriteBackCtlSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "allocate an absolute DBID for WriteBackFull" in {
    val c = CompactChiParams()
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    test(new WriteBackCtl(c, p)) { dut =>
      dut.io.taskIn.valid.poke(true.B)
      dut.io.taskIn.bits.opcode.poke(InternalOpcode.WriteBackFull)
      dut.io.taskIn.bits.srcID.poke(3.U)
      dut.io.taskIn.bits.txnID.poke(7.U)
      dut.io.taskOut.ready.poke(true.B)
      dut.io.drainTask.ready.poke(true.B)
      dut.io.drainDone.valid.poke(false.B)
      dut.io.dataResp.valid.poke(false.B)
      dut.io.taskOut.valid.expect(true.B)
      dut.io.taskOut.bits.dbID.expect(2.U)
      dut.clock.step()
      dut.io.taskIn.valid.poke(false.B)

      dut.io.dataResp.valid.poke(true.B)
      dut.io.dataResp.bits.opcode.poke(CompactChiOpcode.Dat.CopyBackWrData)
      dut.io.dataResp.bits.txnID.poke(2.U)
      dut.io.dataResp.bits.dataID.poke(0.U)
      dut.io.dataResp.bits.data.poke("h1111".U)
      dut.io.writeBack.valid.expect(true.B)
      dut.io.writeBack.bits.id.expect(2.U)
      dut.io.writeBack.bits.beatMask.expect(1.U)
      dut.clock.step()
      dut.io.dataResp.bits.dataID.poke(1.U)
      dut.io.dataResp.bits.data.poke("h2222".U)
      dut.io.writeBack.valid.expect(true.B)
      dut.io.writeBack.bits.beatMask.expect(2.U)
      dut.clock.step()
      dut.io.dataResp.valid.poke(false.B)
      dut.io.drainTask.valid.expect(true.B)
      dut.io.drainTask.bits.drainWriteBack.expect(true.B)
      dut.io.drainTask.bits.writeBackId.expect(2.U)
    }
  }

  it should "reuse a released slot for a same-cycle allocation" in {
    val c = CompactChiParams()
    val p = CacheParams(sets = 2, ways = 2, lineBytes = 64, beatBytes = 32, mshrCount = 2, wbbReserved = 2)
    test(new WriteBackCtl(c, p)) { dut =>
      dut.io.taskIn.valid.poke(true.B)
      dut.io.taskIn.bits.opcode.poke(InternalOpcode.WriteBackFull)
      dut.io.taskIn.bits.srcID.poke(3.U)
      dut.io.taskIn.bits.txnID.poke(7.U)
      dut.io.taskOut.ready.poke(true.B)
      dut.io.drainTask.ready.poke(true.B)
      dut.io.drainDone.valid.poke(false.B)
      dut.io.dataResp.valid.poke(false.B)
      dut.io.taskOut.bits.dbID.expect(2.U)
      dut.clock.step()
      // complete the first writeback: both beats, then the drain
      dut.io.taskIn.valid.poke(false.B)
      dut.io.dataResp.valid.poke(true.B)
      dut.io.dataResp.bits.opcode.poke(CompactChiOpcode.Dat.CopyBackWrData)
      dut.io.dataResp.bits.txnID.poke(2.U)
      dut.io.dataResp.bits.dataID.poke(0.U)
      dut.clock.step()
      dut.io.dataResp.bits.dataID.poke(1.U)
      dut.clock.step()
      dut.io.dataResp.valid.poke(false.B)
      dut.io.drainTask.valid.expect(true.B)
      dut.clock.step() // drain task fires
      // the drain completes in the same cycle a new WriteBackFull arrives
      dut.io.dataResp.valid.poke(true.B)
      dut.io.dataResp.bits.opcode.poke(CompactChiOpcode.Dat.CopyBackWrData)
      dut.io.dataResp.bits.txnID.poke(2.U)
      dut.io.dataResp.bits.dataID.poke(0.U)
      dut.io.drainDone.valid.poke(true.B)
      dut.io.drainDone.bits.poke(2.U)
      dut.io.taskIn.valid.poke(true.B)
      dut.io.taskIn.bits.opcode.poke(InternalOpcode.WriteBackFull)
      dut.io.taskIn.bits.srcID.poke(4.U)
      dut.io.taskIn.bits.txnID.poke(8.U)
      // allocation wins: the same slot is handed out immediately
      dut.io.taskOut.valid.expect(true.B)
      dut.io.taskOut.bits.dbID.expect(2.U)
      dut.clock.step()
      dut.io.drainDone.valid.poke(false.B)
      dut.io.taskIn.valid.poke(false.B)
      dut.io.dataResp.valid.poke(false.B)
      // the old reservation did not clobber the new one
      dut.io.dataResp.valid.poke(true.B)
      dut.io.dataResp.bits.txnID.poke(2.U)
      dut.io.dataResp.bits.dataID.poke(0.U)
      dut.io.writeBack.valid.expect(true.B)
      dut.io.writeBack.bits.id.expect(2.U)
      dut.clock.step()
    }
  }
}

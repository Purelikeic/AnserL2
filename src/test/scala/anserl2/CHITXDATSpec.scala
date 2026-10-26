package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CHITXDATSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "preserve full DAT opcodes and mask invalid copyback data" in {
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32)
    val d = ChiParams()
    test(new CHITXDAT(d, p)) { dut =>
      dut.io.l2NodeId.poke(5.U)
      dut.io.task.valid.poke(false.B)
      dut.io.dat.ready.poke(true.B)
      for ((op, resp) <- Seq(
        (DownstreamDataOpcode.CopyBackWrData, 0),
        (DownstreamDataOpcode.CopyBackWrData, 7),
        (DownstreamDataOpcode.CompData, 1),
        (DownstreamDataOpcode.SnpRespData, 5),
        (DownstreamDataOpcode.SnpRespDataPtl, 5),
        (DownstreamDataOpcode.SnpRespDataFwded, 5),
        (DownstreamDataOpcode.WriteDataCancel, 5))) {
        dut.io.task.valid.poke(true.B)
        dut.io.task.bits.task.chiOpcode.poke(op)
        dut.io.task.bits.task.resp.poke(resp.U)
        dut.io.task.bits.task.fwdState.poke(1.U)
        dut.io.task.bits.task.traceTag.poke(true.B)
        dut.io.task.bits.task.upstreamTraceTag.poke(false.B)
        dut.io.task.bits.task.off.poke(0.U)
        dut.io.task.bits.data.data(0).poke("haaaa".U)
        dut.io.task.bits.data.data(1).poke("hbbbb".U)
        dut.clock.step()
        dut.io.task.valid.poke(false.B)
        dut.io.dat.ready.poke(false.B)
        for (_ <- 0 until 3) {
          dut.io.dat.valid.expect(true.B)
          dut.io.dat.bits.opcode.expect(op)
          dut.io.dat.bits.fwdState.expect(1.U)
          dut.io.dat.bits.traceTag.expect(true.B)
          dut.io.dat.bits.dataCheck.expect(((BigInt(1) << d.dataCheckBits) - 1).U)
          dut.io.dat.bits.poison.expect(0.U)
          dut.io.dat.bits.dataID.expect(0.U)
          dut.io.dat.bits.byteEnable.expect(
            (if (op.litValue == DownstreamDataOpcode.WriteDataCancel.litValue) BigInt(0)
             else if (op.litValue == DownstreamDataOpcode.CopyBackWrData.litValue && resp == 0)
               BigInt(0) else (BigInt(1) << 32) - 1).U)
          dut.clock.step()
        }
        dut.io.dat.ready.poke(true.B)
        dut.clock.step()
        dut.io.dat.bits.dataID.expect(2.U)
        dut.io.dat.bits.opcode.expect(op)
        dut.clock.step()
        dut.io.dat.valid.expect(false.B)
      }
    }
  }
  it should "serialize a partial SnpRespDataPtl from the beat mask" in {
    // Reserved opcode without a producer: the serializer still sends only masked beats.
    val p = CacheParams(capacityBytes = 1024, ways = 2, lineBytes = 64, beatBytes = 32)
    val d = ChiParams()
    test(new CHITXDAT(d, p)) { dut =>
      dut.io.l2NodeId.poke(5.U)
      dut.io.dat.ready.poke(true.B)
      for ((mask, dataId, lane) <- Seq((2, 2, 0xbbbb), (1, 0, 0xaaaa))) {
        dut.io.task.valid.poke(true.B)
        dut.io.task.bits.task.chiOpcode.poke(DownstreamDataOpcode.SnpRespDataPtl)
        dut.io.task.bits.task.resp.poke(6.U)
        dut.io.task.bits.task.off.poke(0.U)
        dut.io.task.bits.task.beatMask.poke(mask.U)
        dut.io.task.bits.data.data(0).poke("haaaa".U)
        dut.io.task.bits.data.data(1).poke("hbbbb".U)
        dut.clock.step()
        dut.io.task.valid.poke(false.B)
        dut.io.dat.valid.expect(true.B)
        dut.io.dat.bits.opcode.expect(DownstreamDataOpcode.SnpRespDataPtl)
        dut.io.dat.bits.dataID.expect(dataId.U)
        dut.io.dat.bits.data.expect(lane.U)
        dut.io.dat.bits.byteEnable.expect(((BigInt(1) << 32) - 1).U)
        dut.io.dat.bits.dataCheck.expect(ChiTestIntegrity.oddParity(lane).U)
        dut.clock.step()
        dut.io.dat.valid.expect(false.B)
        dut.io.task.ready.expect(true.B)
      }
    }
  }

  it should "serialize downstream data with stable backpressure behavior" in {
    val p = CacheParams(capacityBytes = 2048, ways = 2, lineBytes = 64, beatBytes = 32)
    val d = ChiParams()
    test(new CHITXDAT(d, p)) { dut =>
      dut.io.l2NodeId.poke(5.U)
      dut.io.task.valid.poke(true.B)
      dut.io.task.bits.task.tgtID.poke(9.U)
      dut.io.task.bits.task.txnID.poke(4.U)
      dut.io.task.bits.task.chiOpcode.poke(DownstreamDataOpcode.CopyBackWrData)
      dut.io.task.bits.task.resp.poke(7.U)
      dut.io.task.bits.data.data(0).poke("h1111".U)
      dut.io.task.bits.data.data(1).poke("h2222".U)
      dut.io.dat.ready.poke(false.B)
      dut.clock.step()
      dut.io.task.valid.poke(false.B)
      dut.io.dat.valid.expect(true.B)
      dut.io.dat.bits.srcID.expect(5.U)
      dut.io.dat.bits.tgtID.expect(9.U)
      dut.io.dat.bits.opcode.expect(DownstreamDataOpcode.CopyBackWrData)
      dut.io.dat.bits.byteEnable.expect(((BigInt(1) << 32) - 1).U)
      dut.io.dat.bits.dataID.expect(0.U)
      dut.io.dat.bits.data.expect("h1111".U)
      dut.clock.step()
      dut.io.dat.bits.dataID.expect(0.U)
      dut.io.dat.ready.poke(true.B)
      dut.clock.step()
      dut.io.dat.bits.dataID.expect(2.U)
      dut.io.dat.bits.data.expect("h2222".U)
      dut.clock.step()
      dut.io.dat.valid.expect(false.B)
    }
  }
}

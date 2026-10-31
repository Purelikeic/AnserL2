package anserl2

import anserl2.chi.TXDAT
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class DownstreamCopyTXDATSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private val p = CacheParams(capacityBytes = 4096, ways = 2, mshrCount = 4)
  private val d = ChiParams()
  private val allBytes = (BigInt(1) << d.byteEnableBits) - 1
  private def init(dut: TXDAT): Unit = {
    dut.io.l2NodeId.poke(1.U)
    dut.io.in.valid.poke(false.B)
    dut.io.out.ready.poke(false.B)
    for (s <- dut.io.pipeStatusVec) s.valid.poke(false.B)
    dut.io.in.bits.task.txTarget.poke((1 << TxTarget.ChiDat).U)
    dut.io.in.bits.task.tgtID.poke(8.U)
    dut.io.in.bits.task.txnID.poke(41.U)
    dut.io.in.bits.task.homeNID.poke(0.U)
    dut.io.in.bits.task.dbID.poke(0.U)
    dut.io.in.bits.task.chiOpcode.poke(2.U)
    dut.io.in.bits.task.resp.poke(6.U)
    dut.io.in.bits.task.fwdState.poke(0.U)
    dut.io.in.bits.task.corrupt.poke(false.B)
    dut.io.in.bits.task.traceTag.poke(true.B)
    dut.io.in.bits.task.off.poke(0.U)
  }
  private def enqueue(dut: TXDAT, low: BigInt, high: BigInt): Unit = {
    dut.io.in.bits.data.data(0).poke(low.U)
    dut.io.in.bits.data.data(1).poke(high.U)
    dut.io.in.valid.poke(true.B)
    dut.io.in.ready.expect(true.B)
    dut.clock.step()
    dut.io.in.valid.poke(false.B)
  }

  it should "serialize a 64B line with reference DataID order and stable stalled fields" in {
    // SPEC: IHI0050E.b §13.10.49/50: CCID and DataID refer to 16-byte chunks.
    // Reference@101b795 getBeat selects the lowest pending data beat.
    test(new TXDAT(d, p)) { dut =>
      init(dut)
      dut.io.in.bits.task.off.poke(32.U)
      enqueue(dut, BigInt(0x1234), BigInt(0xabcdef))
      for (_ <- 0 until 3) {
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.dataID.expect(0.U)
        dut.io.out.bits.data.expect(0x1234.U)
        dut.io.out.bits.ccID.expect(2.U)
        dut.io.out.bits.txnID.expect(41.U)
        dut.io.out.bits.srcID.expect(1.U)
        dut.io.out.bits.tgtID.expect(8.U)
        dut.io.out.bits.traceTag.expect(true.B)
        dut.io.out.bits.be.expect(allBytes.U)
        dut.io.out.bits.dataCheck.expect(ChiTestIntegrity.oddParity(0x1234).U)
        dut.clock.step()
      }
      dut.io.out.ready.poke(true.B)
      dut.clock.step()
      dut.io.out.valid.expect(true.B)
      dut.io.out.bits.dataID.expect(2.U)
      dut.io.out.bits.data.expect(0xabcdef.U)
      dut.io.out.bits.dataCheck.expect(ChiTestIntegrity.oddParity(0xabcdef).U)
      dut.clock.step()
      dut.io.out.valid.expect(false.B)
    }
  }

  it should "mask disabled outbound bytes without assuming unused input bytes are zero" in {
    // SPEC: IHI0050E.b §2.10.3: CopyBackWrData_I/WriteDataCancel have BE=0;
    // invalid WriteData bytes must be zero. Parity covers the transmitted data.
    test(new TXDAT(d, p)) { dut =>
      init(dut)
      dut.io.out.ready.poke(true.B)
      for (opcode <- Seq(2, 7)) {
        dut.io.in.bits.task.chiOpcode.poke(opcode.U)
        dut.io.in.bits.task.resp.poke(0.U)
        enqueue(dut, BigInt("deadbeef", 16), BigInt("0123456789abcdef", 16))
        for (id <- Seq(0, 2)) {
          dut.io.out.valid.expect(true.B)
          dut.io.out.bits.dataID.expect(id.U)
          dut.io.out.bits.be.expect(0.U)
          dut.io.out.bits.data.expect(0.U)
          dut.io.out.bits.dataCheck.expect(allBytes.U)
          dut.clock.step()
        }
      }
    }
  }

  it should "preserve payload integrity while mapping corrupt data to DERR and Poison" in {
    // SPEC: IHI0050E.b §13.10: DataCheck, Poison and RespErr are separate fields.
    test(new TXDAT(d, p)) { dut =>
      init(dut)
      dut.io.in.bits.task.chiOpcode.poke(6.U)
      dut.io.in.bits.task.resp.poke(1.U)
      dut.io.in.bits.task.fwdState.poke(1.U)
      dut.io.in.bits.task.corrupt.poke(true.B)
      enqueue(dut, BigInt(0x1234), BigInt(0x5678))
      dut.io.out.ready.poke(true.B)
      for ((id, data) <- Seq((0, 0x1234), (2, 0x5678))) {
        dut.io.out.valid.expect(true.B)
        dut.io.out.bits.dataID.expect(id.U)
        dut.io.out.bits.data.expect(data.U)
        dut.io.out.bits.dataCheck.expect(ChiTestIntegrity.oddParity(data).U)
        dut.io.out.bits.be.expect(allBytes.U)
        dut.io.out.bits.respErr.expect(2.U)
        dut.io.out.bits.fwdState.expect(1.U)
        dut.io.out.bits.poison.expect(((1 << d.poisonBits) - 1).U)
        dut.clock.step()
      }
    }
  }

  it should "keep parallel task and beat queues aligned across consecutive packets" in {
    test(new TXDAT(d, p)) { dut =>
      init(dut)
      dut.io.in.bits.task.txnID.poke(11.U)
      enqueue(dut, BigInt(111), BigInt(112))
      dut.io.in.bits.task.txnID.poke(22.U)
      enqueue(dut, BigInt(221), BigInt(222))
      var seen = Seq.empty[(BigInt, BigInt, BigInt)]
      for (cycle <- 0 until 24) {
        val ready = cycle % 3 != 1
        dut.io.out.ready.poke(ready.B)
        if (ready && dut.io.out.valid.peek().litToBoolean) {
          seen :+= ((dut.io.out.bits.txnID.peek().litValue,
            dut.io.out.bits.dataID.peek().litValue, dut.io.out.bits.data.peek().litValue))
        }
        dut.clock.step()
      }
      seen shouldBe Seq((BigInt(11), BigInt(0), BigInt(111)),
        (BigInt(11), BigInt(2), BigInt(112)), (BigInt(22), BigInt(0), BigInt(221)),
        (BigInt(22), BigInt(2), BigInt(222)))
      dut.io.out.valid.expect(false.B)
    }
  }
}

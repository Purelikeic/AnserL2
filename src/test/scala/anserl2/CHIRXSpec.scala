package anserl2

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class CHIRXSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "forward downstream response and data notifications" in {
    val d = ChiParams()
    test(new CHIRXRSP(d)) { dut =>
      dut.io.rsp.valid.poke(true.B)
      dut.io.rsp.bits.txnID.poke(3.U)
      dut.io.rsp.bits.srcID.poke(4.U)
      dut.io.rsp.bits.opcode.poke(DownstreamResponseOpcode.Comp)
      dut.io.resp.valid.expect(true.B)
      dut.io.resp.bits.txnID.expect(3.U)
      dut.io.resp.bits.srcID.expect(4.U)
    }

    test(new CHIRXDAT(d)) { dut =>
      dut.io.dat.valid.poke(true.B)
      dut.io.dat.bits.txnID.poke(5.U)
      dut.io.dat.bits.homeNID.poke(6.U)
      dut.io.dat.bits.opcode.poke(DownstreamDataOpcode.CompData)
      dut.io.dat.bits.dataID.poke(2.U)
      dut.io.dat.bits.data.poke("habc".U)
      dut.io.dat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(BigInt("abc", 16)).U)
      dut.io.dat.bits.poison.poke(0.U)
      dut.io.data.bits.txnID.expect(5.U)
      dut.io.data.bits.dataID.expect(2.U)
      dut.io.data.bits.data.expect("habc".U)
      dut.clock.step()
      // Poison is not a DataCheck error and passes to MSHRCtl.
      dut.io.dat.bits.poison.poke(1.U)
      dut.io.data.bits.poison.expect(1.U)
      dut.clock.step()
    }
  }

  // Opcodes that are legal on the E.b channel but never valid for a cacheable Slice.
  for (op <- Seq(DownstreamResponseOpcode.DBIDResp, DownstreamResponseOpcode.DBIDRespOrd,
    DownstreamResponseOpcode.ReadReceipt, DownstreamResponseOpcode.SnpResp)) {
    it should s"reject cacheable RXRSP opcode 0x${op.litValue.toString(16)}" in {
      assertThrows[ChiselAssertionError] {
        test(new CHIRXRSP(ChiParams())) { dut =>
          dut.io.rsp.valid.poke(true.B)
          dut.io.rsp.bits.opcode.poke(op)
          dut.clock.step()
        }
      }
    }
  }

  for (op <- Seq(DownstreamDataOpcode.SnpRespDataPtl, DownstreamDataOpcode.WriteDataCancel,
    DownstreamDataOpcode.NonCopyBackWrData, DownstreamDataOpcode.CopyBackWrData)) {
    it should s"reject cacheable RXDAT opcode 0x${op.litValue.toString(16)}" in {
      assertThrows[ChiselAssertionError] {
        test(new CHIRXDAT(ChiParams())) { dut =>
          dut.io.dat.valid.poke(true.B)
          dut.io.dat.bits.opcode.poke(op)
          dut.io.dat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(0).U)
          dut.clock.step()
        }
      }
    }
  }

  it should "reject a cacheable RXDAT DataCheck error at the boundary" in {
    val d = ChiParams()
    assertThrows[ChiselAssertionError] {
      test(new CHIRXDAT(d)) { dut =>
        dut.io.dat.valid.poke(true.B)
        dut.io.dat.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.dat.bits.data.poke("habc".U)
        dut.io.dat.bits.dataCheck.poke((ChiTestIntegrity.oddParity(BigInt("abc", 16)) ^ 1).U)
        dut.io.dat.bits.poison.poke(0.U)
        dut.clock.step()
      }
    }
  }
}

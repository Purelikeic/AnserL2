package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class CompactChiProtocolHarness extends Module {
  val io = IO(new Bundle {
    val opcode = Input(UInt(6.W))
    val expCompStash = Input(Bool())
    val downstreamOpcode = Input(UInt(7.W))
    val supported = Output(Bool())
    val internalOpcode = Output(UInt(4.W))
    val txTarget = Output(UInt(TxTarget.width.W))
    val victim = Output(Bool())
    val needsCompAck = Output(Bool())
  })

  io.supported := CompactChiRequest.isSupported(io.opcode)
  io.internalOpcode := CompactChiRequest.internalOpcode(io.opcode)
  io.txTarget := CompactChiRequest.initialTxTarget(io.opcode, io.expCompStash)
  io.victim := DownstreamChiRequest.isVictim(io.downstreamOpcode)
  io.needsCompAck := DownstreamChiRequest.needsCompAck(io.downstreamOpcode)
}

class CompactChiProtocolSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "classify every supported Compact CHI request" in {
    val rows = Seq(
      (CompactChiOpcode.Req.ReadOnce, InternalOpcode.ReadOnce, 1 << TxTarget.CchiDat),
      (CompactChiOpcode.Req.ReadShared, InternalOpcode.ReadShared, 1 << TxTarget.CchiDat),
      (CompactChiOpcode.Req.ReadUnique, InternalOpcode.ReadUnique,
        (1 << TxTarget.CchiRsp) | (1 << TxTarget.CchiDat)),
      (CompactChiOpcode.Req.MakeUnique, InternalOpcode.MakeUnique, 1 << TxTarget.CchiRsp),
      (CompactChiOpcode.Req.CleanShared, InternalOpcode.CleanShared, 1 << TxTarget.CchiRsp),
      (CompactChiOpcode.Req.CleanInvalid, InternalOpcode.CleanInvalid, 1 << TxTarget.CchiRsp),
      (CompactChiOpcode.Req.MakeInvalid, InternalOpcode.MakeInvalid, 1 << TxTarget.CchiRsp),
      (CompactChiOpcode.Req.StashShared, InternalOpcode.StashShared, 0),
      (CompactChiOpcode.Req.StashUnique, InternalOpcode.StashUnique, 0)
    )
    test(new CompactChiProtocolHarness) { dut =>
      dut.io.expCompStash.poke(false.B)
      dut.io.downstreamOpcode.poke(0.U)
      for ((opcode, internal, target) <- rows) {
        dut.io.opcode.poke(opcode)
        dut.io.supported.expect(true.B)
        dut.io.internalOpcode.expect(internal)
        dut.io.txTarget.expect(target.U)
      }
      dut.io.opcode.poke("h05".U)
      dut.io.supported.expect(false.B)
      dut.io.txTarget.expect(0.U)
      for (opcode <- Seq(CompactChiOpcode.Req.StashShared, CompactChiOpcode.Req.StashUnique)) {
        dut.io.opcode.poke(opcode)
        dut.io.expCompStash.poke(true.B)
        dut.io.txTarget.expect((1 << TxTarget.CchiRsp).U)
      }
    }
  }

  it should "classify downstream Victim and CompAck requests" in {
    val victimOps = Seq(DownstreamOpcode.Evict, DownstreamOpcode.WriteBackFull,
      DownstreamOpcode.WriteCleanFull, DownstreamOpcode.WriteEvictOrEvict)
    val ackOps = Seq(DownstreamOpcode.ReadNotSharedDirty, DownstreamOpcode.ReadUnique,
      DownstreamOpcode.MakeUnique, DownstreamOpcode.WriteEvictOrEvict)
    val allOps = (victimOps ++ ackOps ++ Seq(DownstreamOpcode.CleanShared)).distinct
    test(new CompactChiProtocolHarness) { dut =>
      dut.io.opcode.poke(CompactChiOpcode.Req.ReadOnce)
      dut.io.expCompStash.poke(false.B)
      for (opcode <- allOps) {
        dut.io.downstreamOpcode.poke(opcode)
        dut.io.victim.expect(victimOps.exists(_.litValue == opcode.litValue).B)
        dut.io.needsCompAck.expect(ackOps.exists(_.litValue == opcode.litValue).B)
      }
    }
  }
}

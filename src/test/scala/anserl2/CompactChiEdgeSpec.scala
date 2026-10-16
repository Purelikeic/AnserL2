package anserl2

import anserl2.compactchi._
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class CompactChiEdgeHarness(c: CompactChiParams) extends Module {
  val io = IO(new Bundle {
    val req = Input(UInt(c.reqOpcodeBits.W))
    val evt = Input(UInt(c.evtOpcodeBits.W))
    val upRsp = Input(UInt(c.upRspOpcodeBits.W))
    val upDat = Input(UInt(c.upDatOpcodeBits.W))
    val downRsp = Input(UInt(c.downRspOpcodeBits.W))
    val downDat = Input(UInt(1.W))
    val snp = Input(UInt(c.snpOpcodeBits.W))
    val reqLegal = Output(Bool())
    val evtLegal = Output(Bool())
    val upRspLegal = Output(Bool())
    val upDatLegal = Output(Bool())
    val downRspLegal = Output(Bool())
    val downDatLegal = Output(Bool())
    val snpLegal = Output(Bool())
  })
  io.reqLegal := CompactChiEdge.legalReq(io.req)
  io.evtLegal := CompactChiEdge.legalEvt(io.evt)
  io.upRspLegal := CompactChiEdge.legalUpRsp(io.upRsp)
  io.upDatLegal := CompactChiEdge.legalUpDat(io.upDat)
  io.downRspLegal := CompactChiEdge.legalDownRsp(io.downRsp)
  io.downDatLegal := CompactChiEdge.legalDownDat(io.downDat)
  io.snpLegal := CompactChiEdge.legalSnp(io.snp)
}

class CompactChiEdgeSpec extends AnyFlatSpec with ChiselScalatestTester {
  it should "validate the supported Compact CHI endpoint message sets" in {
    val c = CompactChiParams()
    test(new CompactChiEdgeHarness(c)) { dut =>
      dut.io.req.poke(CompactChiOpcode.Req.ReadShared)
      dut.io.evt.poke(CompactChiOpcode.Evt.WriteBackFull)
      dut.io.upRsp.poke(CompactChiOpcode.Rsp.CompAck)
      dut.io.upDat.poke(CompactChiOpcode.Dat.SnpRespData)
      dut.io.downRsp.poke(CompactChiOpcode.Rsp.CompCMO)
      dut.io.downDat.poke(CompactChiOpcode.Dat.CompData)
      dut.io.snp.poke(CompactChiOpcode.Snp.SnpToClean)
      dut.io.reqLegal.expect(true.B)
      dut.io.evtLegal.expect(true.B)
      dut.io.upRspLegal.expect(true.B)
      dut.io.upDatLegal.expect(true.B)
      dut.io.downRspLegal.expect(true.B)
      dut.io.downDatLegal.expect(true.B)
      dut.io.snpLegal.expect(true.B)

      dut.io.req.poke("h05".U)
      dut.io.upDat.poke("h1".U)
      dut.io.downRsp.poke("h5".U)
      dut.io.downDat.poke("h1".U)
      dut.io.reqLegal.expect(false.B)
      dut.io.evtLegal.expect(true.B)
      dut.io.upRspLegal.expect(true.B)
      dut.io.upDatLegal.expect(false.B)
      dut.io.downRspLegal.expect(false.B)
      dut.io.downDatLegal.expect(false.B)
      dut.io.snpLegal.expect(true.B)
    }
  }
}

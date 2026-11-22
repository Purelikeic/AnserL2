package anserl2.compactchi

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec

class TlFullLineAcquirePermSpec extends AnyFlatSpec with ChiselScalatestTester {
  for (enabled <- Seq(false, true)) {
    it should s"map a full-line store permission request with dataless mode $enabled" in {
      val c = CompactChiParams(tagAliasBits = 1)
      val config = TlCompactChiEndpointConfig(2, 0, 1, 0xd, true, fullLineAcquirePerm = enabled)
      test(new TlCompactChiEndpoint(c, 1, config)) { dut =>
        val io = dut.io
        val chi = io.chi
        io.a.valid.poke(false.B)
        io.c.valid.poke(false.B)
        io.e.valid.poke(false.B)
        io.b.ready.poke(true.B)
        io.d.ready.poke(false.B)
        io.aAlias.poke(0.U)
        chi.req.ready.poke(true.B)
        chi.evt.ready.poke(true.B)
        chi.txDat.ready.poke(true.B)
        chi.txRsp.ready.poke(false.B)
        chi.rxRsp.valid.poke(false.B)
        chi.rxDat.valid.poke(false.B)
        chi.rxSnp.valid.poke(false.B)

        def acquire(opcode: Int, src: Int, addr: Int): BigInt = {
          io.a.bits.opcode.poke(opcode.U)
          io.a.bits.param.poke(TlCompactChiMap.Grow.NtoT.U)
          io.a.bits.source.poke(src.U)
          io.a.bits.size.poke(6.U)
          io.a.bits.address.poke(addr.U)
          io.a.valid.poke(true.B)
          io.a.ready.expect(true.B)
          chi.req.valid.expect(true.B)
          val dataless = enabled && opcode == TlCompactChiMap.A.AcquirePerm
          chi.req.bits.opcode.expect(if (dataless) CompactChiOpcode.Req.MakeUnique else CompactChiOpcode.Req.ReadUnique)
          chi.req.bits.expCompData.expect((!dataless).B)
          val txn = chi.req.bits.txnID.peek().litValue
          dut.clock.step()
          io.a.valid.poke(false.B)
          txn
        }
        val txn = acquire(TlCompactChiMap.A.AcquirePerm, 7, 0x8000)
        if (enabled) {
          chi.rxDat.bits.srcID.poke(0.U)
          chi.rxDat.bits.tgtID.poke(2.U)
          chi.rxDat.bits.opcode.poke(CompactChiOpcode.Dat.CompData)
          chi.rxDat.bits.resp.poke(2.U)
          chi.rxDat.bits.txnID.poke(txn.U)
          chi.rxDat.valid.poke(true.B)
          chi.rxDat.ready.expect(false.B)
          io.d.valid.expect(false.B)
          chi.rxDat.valid.poke(false.B)

          chi.rxRsp.bits.opcode.poke(CompactChiOpcode.Rsp.Comp)
          chi.rxRsp.bits.srcID.poke(0.U)
          chi.rxRsp.bits.tgtID.poke(2.U)
          chi.rxRsp.bits.txnID.poke(txn.U)
          chi.rxRsp.bits.dbID.poke(47.U)
          chi.rxRsp.bits.resp.poke(1.U)
          chi.rxRsp.valid.poke(true.B)
          io.d.valid.expect(false.B)
          chi.rxRsp.ready.expect(false.B)
          chi.rxRsp.bits.resp.poke(2.U)
          for (_ <- 0 until 3) {
            chi.rxRsp.ready.expect(false.B)
            io.d.valid.expect(true.B)
            io.d.bits.opcode.expect(TlCompactChiMap.D.Grant.U)
            io.d.bits.param.expect(TlCompactChiMap.Cap.toT.U)
            io.d.bits.source.expect(7.U)
            io.d.bits.sink.expect(txn.U)
            dut.clock.step()
          }
          io.d.ready.poke(true.B)
          chi.rxRsp.ready.expect(true.B)
          dut.clock.step()
          chi.rxRsp.valid.poke(false.B)
          io.d.valid.expect(false.B)
          io.e.bits.sink.poke(txn.U)
          io.e.valid.poke(true.B)
          chi.txRsp.valid.expect(true.B)
          chi.txRsp.bits.opcode.expect(CompactChiOpcode.Rsp.CompAck)
          chi.txRsp.bits.txnID.expect(47.U)
          io.e.ready.expect(false.B)
          chi.txRsp.ready.poke(true.B)
          io.e.ready.expect(true.B)
          dut.clock.step()
          io.e.valid.poke(false.B)
          assert(acquire(TlCompactChiMap.A.AcquireBlock, 9, 0x9000) == txn)
        }
      }
    }
  }
}

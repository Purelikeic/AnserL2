package anserl2

import anserl2.chi.LinkMonitor
import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class LinkLayerSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  private def clear(dut: LinkMonitor): Unit = {
    dut.io.nodeID.poke(3.U)
    dut.io.exitco.poke(false.B)
    dut.io.out.tx.linkactiveack.poke(true.B)
    dut.io.out.rx.linkactivereq.poke(true.B)
    dut.io.out.syscoack.poke(true.B)
    dut.io.out.tx.req.lcrdv.poke(false.B)
    dut.io.out.tx.rsp.lcrdv.poke(false.B)
    dut.io.out.tx.dat.lcrdv.poke(false.B)
    dut.io.out.rx.snp.flitv.poke(false.B)
    dut.io.out.rx.rsp.flitv.poke(false.B)
    dut.io.out.rx.dat.flitv.poke(false.B)
    dut.io.in.tx.req.valid.poke(false.B)
    dut.io.in.tx.rsp.valid.poke(false.B)
    dut.io.in.tx.dat.valid.poke(false.B)
    dut.io.in.rx.snp.ready.poke(true.B)
    dut.io.in.rx.rsp.ready.poke(true.B)
    dut.io.in.rx.dat.ready.poke(true.B)
  }

  it should "activate both directions and expose system coherency" in {
    test(new LinkMonitor(ChiParams())) { dut =>
      clear(dut)
      dut.clock.step(4)
      dut.io.out.tx.linkactivereq.expect(true.B)
      dut.io.out.rx.linkactiveack.expect(true.B)
      dut.io.out.syscoreq.expect(true.B)
      dut.io.out.txsactive.expect(true.B)
      dut.io.exitco.poke(true.B)
      dut.clock.step(4)
      dut.io.out.syscoreq.expect(false.B)
    }
  }

  it should "withhold TXREQ until a link credit is available and preserve the flit" in {
    test(new LinkMonitor(ChiParams())) { dut =>
      clear(dut)
      dut.clock.step(4)
      dut.io.in.tx.req.valid.poke(true.B)
      dut.io.in.tx.req.bits.opcode.poke(DownstreamOpcode.ReadNoSnp)
      dut.io.in.tx.req.bits.txnID.poke(17.U)
      dut.io.in.tx.req.bits.srcID.poke(99.U)
      dut.io.in.tx.req.bits.tgtID.poke(7.U)
      dut.io.in.tx.req.bits.addr.poke("h4000".U)
      dut.io.in.tx.req.bits.size.poke(6.U)
      dut.io.in.tx.req.bits.memAttr.allocate.poke(false.B)
      dut.io.in.tx.req.bits.memAttr.cacheable.poke(true.B)
      dut.io.in.tx.req.bits.memAttr.device.poke(false.B)
      dut.io.in.tx.req.bits.memAttr.ewa.poke(false.B)
      dut.io.out.tx.req.lcrdv.poke(false.B)
      dut.io.in.tx.req.ready.expect(false.B)
      dut.io.out.tx.req.lcrdv.poke(true.B)
      dut.clock.step()
      dut.io.out.tx.req.lcrdv.poke(false.B)
      dut.io.in.tx.req.ready.expect(true.B)
      dut.clock.step()
      dut.io.in.tx.req.valid.poke(false.B)
      dut.io.out.tx.req.flitv.expect(true.B)
      dut.io.out.tx.req.flit.peek().litValue should not be 0
    }
  }
}

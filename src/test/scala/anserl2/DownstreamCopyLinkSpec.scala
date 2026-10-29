package anserl2

import anserl2.chi._
import chisel3._
import chisel3.util._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class LinkCreditReturnHarness(blocking: Boolean) extends Module {
  val io = IO(new Bundle {
    val state = Input(UInt(2.W))
    val msg = Flipped(Valid(new CHIRSP(ChiParams())))
    val out = Decoupled(new CHIRSP(ChiParams()))
    val credit = Output(Bool())
    val reclaimed = Output(Bool())
  })
  val receiver = Module(new LCredit2Decoupled(new CHIRSP(ChiParams()), 2, blocking))
  receiver.io.state := LinkState(io.state)
  receiver.io.in.flitpend := true.B
  receiver.io.in.flitv := io.msg.valid
  receiver.io.in.flit := ChiTestWire.pack(io.msg.bits)
  io.out <> receiver.io.out
  io.credit := receiver.io.in.lcrdv
  io.reclaimed := receiver.io.reclaimLCredit
}

class LinkRequestEncodeHarness extends Module {
  private val d = ChiParams()
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new CHIREQ(d)))
    val credit = Input(Bool())
    val valid = Output(Bool())
    val flit = Output(UInt((new CHIREQ(d)).getWidth.W))
  })
  val tx = Module(new Decoupled2LCredit(new CHIREQ(d)))
  tx.io.in <> io.in
  tx.io.out.lcrdv := io.credit
  tx.io.state := LinkState(LinkStates.RUN)
  io.valid := tx.io.out.flitv
  io.flit := tx.io.out.flit
}

class DownstreamCopyLinkSpec extends AnyFlatSpec with ChiselScalatestTester with Matchers {
  it should "encode the E.b physical request fields from bit zero" in {
    // SPEC: IHI0050E.b §13.9.1, Table 13-6: QoS is bits[3:0], then
    // TgtID, SrcID, TxnID, ReturnNID, StashNIDValid, ReturnTxnID, Opcode,\n    // Size and Addr in ascending bit position.
    test(new LinkRequestEncodeHarness) { dut =>
      dut.io.in.valid.poke(false.B)
      dut.io.credit.poke(true.B)
      dut.clock.step()
      dut.io.credit.poke(false.B)
      dut.io.in.bits.qos.poke(5.U)
      dut.io.in.bits.tgtID.poke(8.U)
      dut.io.in.bits.srcID.poke(1.U)
      dut.io.in.bits.txnID.poke(17.U)
      dut.io.in.bits.returnNID.poke(0.U)
      dut.io.in.bits.stashNIDValid.poke(false.B)
      dut.io.in.bits.returnTxnID.poke(0.U)
      dut.io.in.bits.opcode.poke(7.U)
      dut.io.in.bits.size.poke(6.U)
      dut.io.in.bits.addr.poke(0x123440.U)
      dut.io.in.bits.allowRetry.poke(true.B)
      dut.io.in.bits.memAttr.allocate.poke(true.B)
      dut.io.in.bits.memAttr.cacheable.poke(true.B)
      dut.io.in.bits.memAttr.ewa.poke(true.B)
      dut.io.in.bits.snpAttr.poke(true.B)
      dut.io.in.bits.expCompAck.poke(true.B)
      dut.io.in.valid.poke(true.B)
      dut.io.in.ready.expect(true.B)
      dut.clock.step()
      dut.io.in.valid.poke(false.B)
      dut.io.valid.expect(true.B)
      val flit = dut.io.flit.peek().litValue
      def field(lo: Int, width: Int): BigInt = (flit >> lo) & ((BigInt(1) << width) - 1)
      field(0, 4) shouldBe 5
      field(4, 11) shouldBe 8
      field(15, 11) shouldBe 1
      field(26, 12) shouldBe 17
      field(38, 11) shouldBe 0
      field(49, 1) shouldBe 0
      field(50, 12) shouldBe 0
      field(62, 7) shouldBe 7
      field(69, 3) shouldBe 6
      field(72, 48) shouldBe BigInt(0x123440)
    }
  }

  for (blocking <- Seq(true, false)) {
    it should s"reclaim credits by zero opcode and TxnID while ignoring other fields (blocking=$blocking)" in {
      // SPEC: IHI0050E.b §13.11: link flits have Opcode=0 and TxnID=0;
      // remaining fields are unused and can have any value. §14.2.1: one
      // previously issued credit per transfer, including during deactivation.
      test(new LinkCreditReturnHarness(blocking)) { dut =>
        dut.io.state.poke(2.U)
        dut.io.msg.valid.poke(false.B)
        dut.io.out.ready.poke(true.B)
        var credits = 0
        for (_ <- 0 until 4) {
          if (dut.io.credit.peek().litToBoolean) credits += 1
          dut.clock.step()
        }
        credits shouldBe 2
        dut.io.state.poke(3.U)
        dut.io.out.ready.poke(false.B)
        dut.io.msg.bits.opcode.poke(0.U)
        dut.io.msg.bits.txnID.poke(0.U)
        dut.io.msg.bits.srcID.poke(7.U)
        dut.io.msg.bits.tgtID.poke(9.U)
        dut.io.msg.bits.traceTag.poke(true.B)
        dut.io.msg.bits.pCrdType.poke(3.U)
        dut.io.msg.valid.poke(true.B)
        for (_ <- 0 until 2) {
          dut.io.out.valid.expect(false.B)
          dut.clock.step()
        }
        dut.io.msg.valid.poke(false.B)
        for (_ <- 0 until 2) {
          dut.io.out.valid.expect(false.B)
          dut.clock.step()
        }
        dut.io.reclaimed.expect(true.B)
        dut.io.credit.expect(false.B)
      }
    }
  }
}

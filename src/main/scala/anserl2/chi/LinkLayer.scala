/** *************************************************************************************
  * Copyright (c) 2020-2021 Institute of Computing Technology, Chinese Academy of Sciences
  * Copyright (c) 2020-2021 Peng Cheng Laboratory
  *
  * XiangShan is licensed under Mulan PSL v2.
  * Source: CoupledL2/src/main/scala/coupledL2/tl2chi/chi/LinkLayer.scala.
  * The standalone constructor parameters replace diplomacy Parameters only;
  * link activation, L-Credit accounting, and sysco behavior are retained.
  * *************************************************************************************
  */

package anserl2.chi

import anserl2.{ChiParams, Sam, SamEntry}
import chisel3._
import chisel3.util._

class ChannelIO[T <: Data](gen: T) extends Bundle {
  val flitpend = Output(Bool())
  val flitv = Output(Bool())
  val flit = Output(UInt(gen.getWidth.W))
  val lcrdv = Input(Bool())
}
object ChannelIO {
  def apply[T <: Data](gen: T): ChannelIO[T] = new ChannelIO(gen)
}

trait HasLinkSwitch { this: Bundle =>
  val linkactivereq = Output(Bool())
  val linkactiveack = Input(Bool())
}
trait HasPortSwitch { this: Bundle =>
  val txsactive = Output(Bool())
  val rxsactive = Input(Bool())
}
trait HasSystemCoherencyInterface { this: Bundle =>
  val syscoreq = Output(Bool())
  val syscoack = Input(Bool())
}

class DownwardsLinkIO(d: ChiParams) extends Bundle with HasLinkSwitch {
  val req = ChannelIO(new CHIREQ(d))
  val rsp = ChannelIO(new CHIRSP(d))
  val dat = ChannelIO(new CHIDAT(d))
}
class UpwardsLinkIO(d: ChiParams) extends Bundle with HasLinkSwitch {
  val rsp = ChannelIO(new CHIRSP(d))
  val dat = ChannelIO(new CHIDAT(d))
  val snp = ChannelIO(new CHISNP(d))
}
class DecoupledDownwardsLinkIO(d: ChiParams) extends Bundle {
  val req = Decoupled(new CHIREQ(d))
  val rsp = Decoupled(new CHIRSP(d))
  val dat = Decoupled(new CHIDAT(d))
}
class DecoupledUpwardsLinkIO(d: ChiParams) extends Bundle {
  val rsp = Decoupled(new CHIRSP(d))
  val dat = Decoupled(new CHIDAT(d))
  val snp = Decoupled(new CHISNP(d))
}
class PortIO(d: ChiParams) extends Bundle with HasPortSwitch with HasSystemCoherencyInterface {
  val tx = new DownwardsLinkIO(d)
  val rx = Flipped(new UpwardsLinkIO(d))
}
class DecoupledPortIO(d: ChiParams) extends Bundle {
  val tx = new DecoupledDownwardsLinkIO(d)
  val rx = Flipped(new DecoupledUpwardsLinkIO(d))
}

object LinkStates {
  val width = 2
  def STOP = 0.U(width.W)
  def ACTIVATE = 1.U(width.W)
  def RUN = 2.U(width.W)
  def DEACTIVATE = 3.U(width.W)
}
class LinkState extends Bundle { val state = UInt(LinkStates.width.W) }
object LinkState {
  def apply(s: UInt): LinkState = { val x = Wire(new LinkState); x.state := s; x }
  def onReset: LinkState = LinkState(LinkStates.STOP)
}

class LCredit2Decoupled[T <: Data](gen: T, lcreditNum: Int = 4, blocking: Boolean = true) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(ChannelIO(gen.cloneType))
    val out = Decoupled(gen.cloneType)
    val state = Input(new LinkState)
    val reclaimLCredit = Output(Bool())
  })
  require(lcreditNum <= 15 && lcreditNum > 0)
  val enableLCredit = io.state.state === LinkStates.RUN
  val lcreditsWidth = log2Ceil(lcreditNum) + 1
  val lcreditInflight = RegInit(0.U(lcreditsWidth.W))
  val lcreditPool = RegInit(lcreditNum.U(lcreditsWidth.W))
  val lcreditOut = Wire(Bool())
  val ready = lcreditInflight =/= 0.U
  val accept = ready && io.in.flitv
  when (lcreditOut) {
    when (!accept) { lcreditInflight := lcreditInflight + 1.U; lcreditPool := lcreditPool - 1.U }
  }.otherwise {
    when (accept) { lcreditInflight := lcreditInflight - 1.U; lcreditPool := lcreditPool + 1.U }
  }
  assert(lcreditInflight + lcreditPool === lcreditNum.U)
  io.in.lcrdv := RegNext(lcreditOut, init = false.B)
  io.reclaimLCredit := lcreditInflight === 0.U

  if (blocking) {
    val queue = Module(new Queue(gen.cloneType, lcreditNum, pipe = true, flow = false))
    lcreditOut := lcreditPool > queue.io.count && enableLCredit
    queue.io.enq.valid := accept
    queue.io.enq.bits := io.in.flit.asTypeOf(gen.cloneType)
    assert(!accept || queue.io.enq.ready)
    io.out <> queue.io.deq
    when (queue.io.deq.valid && queue.io.deq.bits.asUInt === 0.U) {
      queue.io.deq.ready := true.B
      io.out.valid := false.B
    }
  } else {
    val lcreditReturn = WireDefault(false.B)
    lcreditOut := lcreditPool > 0.U && enableLCredit && io.out.ready
    io.out.valid := accept && !lcreditReturn
    io.out.bits := io.in.flit.asTypeOf(gen.cloneType)
    when (io.out.bits.asUInt === 0.U) { lcreditReturn := true.B }
  }
}
object LCredit2Decoupled {
  def apply[T <: Data](left: ChannelIO[T], right: DecoupledIO[T], state: LinkState,
    reclaimLCredit: Bool, d: ChiParams, lcreditNum: Int = 4, blocking: Boolean = true): Unit = {
    val mod = Module(new LCredit2Decoupled(right.bits.cloneType, lcreditNum, blocking))
    mod.io.in <> left
    right <> mod.io.out
    mod.io.state := state
    reclaimLCredit := mod.io.reclaimLCredit
  }
}

class Decoupled2LCredit[T <: Data](gen: T) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(gen.cloneType))
    val out = ChannelIO(gen.cloneType)
    val state = Input(new LinkState)
  })
  val state = io.state.state
  val disableFlit = state === LinkStates.STOP || state === LinkStates.ACTIVATE
  val disableLCredit = state === LinkStates.STOP
  val acceptLCredit = io.out.lcrdv && !disableLCredit
  val lcreditsMax = 15
  val lcreditPool = RegInit(0.U(log2Ceil(lcreditsMax).W))
  val returnLCreditValid = !io.in.valid && state === LinkStates.DEACTIVATE && lcreditPool =/= 0.U
  val flitv = io.in.fire || returnLCreditValid
  when (acceptLCredit) {
    when (!flitv) { lcreditPool := lcreditPool + 1.U; assert(lcreditPool + 1.U =/= 0.U) }
  }.otherwise { when (flitv) { lcreditPool := lcreditPool - 1.U } }
  io.in.ready := lcreditPool =/= 0.U && !disableFlit
  io.out.flitpend := RegNext(true.B, init = false.B)
  io.out.flitv := RegNext(flitv, init = false.B)
  io.out.flit := RegEnable(Mux(io.in.valid, io.in.bits.asUInt, 0.U), flitv)
}
object Decoupled2LCredit {
  def apply[T <: Data](left: DecoupledIO[T], right: ChannelIO[T], state: LinkState): Unit = {
    val mod = Module(new Decoupled2LCredit(left.bits.cloneType))
    mod.io.in <> left; right <> mod.io.out; mod.io.state := state
  }
}

class Decoupled2Source[T <: Data](gen: T) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(Decoupled(gen.cloneType))
    val out = ChannelIO(gen.cloneType)
    val state = Input(new LinkState)
    val sourceReady = Input(Bool())
  })
  val state = io.state.state
  val disableFlit = state === LinkStates.STOP || state === LinkStates.ACTIVATE
  val sourceReadyR = RegNext(io.sourceReady, init = true.B)
  val flitv = io.in.valid && sourceReadyR && !disableFlit
  io.in.ready := sourceReadyR && !disableFlit
  io.out.flitpend := RegNext(true.B, init = false.B)
  io.out.flitv := RegNext(flitv, init = false.B)
  io.out.flit := RegEnable(io.in.bits.asUInt, flitv)
}
object Decoupled2Source {
  def apply[T <: Data](left: DecoupledIO[T], right: ChannelIO[T], state: LinkState, sourceReady: Bool): Unit = {
    val mod = Module(new Decoupled2Source(left.bits.cloneType))
    mod.io.in <> left; right <> mod.io.out; mod.io.state := state; mod.io.sourceReady := sourceReady
  }
}

class LinkMonitor(d: ChiParams, txSourceReady: Boolean = false, enableL2Flush: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val in = Flipped(new DecoupledPortIO(d))
    val out = new PortIO(d)
    val nodeID = Input(UInt(d.nodeIdBits.W))
    val exitco = Input(Bool())
  })
  val txState = RegInit(LinkStates.STOP)
  val rxState = RegInit(LinkStates.STOP)
  Seq(txState, rxState).zip(Seq(io.out.tx, io.out.rx)).foreach { case (state, link) =>
    state := MuxLookup(Cat(link.linkactivereq, link.linkactiveack), LinkStates.STOP)(Seq(
      Cat(true.B, false.B) -> LinkStates.ACTIVATE,
      Cat(true.B, true.B) -> LinkStates.RUN,
      Cat(false.B, true.B) -> LinkStates.DEACTIVATE,
      Cat(false.B, false.B) -> LinkStates.STOP))
  }
  val rxsnpDeact, rxrspDeact, rxdatDeact = Wire(Bool())
  val rxDeact = rxsnpDeact && rxrspDeact && rxdatDeact
  if (txSourceReady) {
    Decoupled2Source(setSrcID(io.in.tx.req, io.nodeID), io.out.tx.req, LinkState(txState), true.B)
    Decoupled2Source(setSrcID(io.in.tx.rsp, io.nodeID), io.out.tx.rsp, LinkState(txState), true.B)
    Decoupled2Source(setSrcID(io.in.tx.dat, io.nodeID), io.out.tx.dat, LinkState(txState), true.B)
  } else {
    Decoupled2LCredit(setSrcID(io.in.tx.req, io.nodeID), io.out.tx.req, LinkState(txState))
    Decoupled2LCredit(setSrcID(io.in.tx.rsp, io.nodeID), io.out.tx.rsp, LinkState(txState))
    Decoupled2LCredit(setSrcID(io.in.tx.dat, io.nodeID), io.out.tx.dat, LinkState(txState))
  }
  LCredit2Decoupled(io.out.rx.snp, io.in.rx.snp, LinkState(rxState), rxsnpDeact, d)
  LCredit2Decoupled(io.out.rx.rsp, io.in.rx.rsp, LinkState(rxState), rxrspDeact, d, 15, false)
  LCredit2Decoupled(io.out.rx.dat, io.in.rx.dat, LinkState(rxState), rxdatDeact, d, 15, false)
  val exitcoDone = !io.out.syscoreq && !io.out.syscoack && RegNext(true.B, init = false.B)
  io.out.tx.linkactivereq := RegNext(!exitcoDone, init = false.B)
  io.out.rx.linkactiveack := RegNext(RegNext(io.out.rx.linkactivereq) || !rxDeact, init = false.B)
  io.out.syscoreq := RegNext(!io.exitco, init = false.B)
  io.out.txsactive := RegNext(!exitcoDone, init = false.B)

  def setSrcID[T <: Data](in: DecoupledIO[T], srcID: UInt): DecoupledIO[T] = {
    val out = Wire(in.cloneType)
    out <> in
    out.bits match {
      case b: Bundle => b.elements.get("srcID").foreach(_ := srcID)
      case _ =>
    }
    out
  }
}

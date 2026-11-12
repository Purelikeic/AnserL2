package anserl2

import anserl2.compactchi._

import anserl2.chi._
import chisel3._
import chisel3.util._

/** Native-tester Home link boundary. The DUT only sees physical E.b traffic.
  * FIFO capacity reserves real L-credits; software ready stalls FIFO consumption.
  * The external selected names are views of Home-side packets, not legacy DUT taps.
  */
class NativeTestTop(c: CompactChiParams, d: ChiParams, p: CacheParams,
  prefetchConfig: prefetch.PrefetchConfig = prefetch.PrefetchConfig()) extends Module {
  val cache = Module(new L2Cache(c, d, p, prefetchConfig = prefetchConfig))
  override def desiredName: String = "NativeTestTop"
  val io = IO(cache.io.cloneType)
  io <> cache.io
  val homeAck = RegInit(false.B)
  val txState = Wire(new LinkState)
  txState.state := MuxLookup(Cat(cache.io.chi.tx.linkactivereq, homeAck), LinkStates.STOP)(Seq(
    "b10".U -> LinkStates.ACTIVATE, "b11".U -> LinkStates.RUN, "b01".U -> LinkStates.DEACTIVATE))
  val req = Module(new LCredit2Decoupled(new CHIREQ(d), 4))
  val rsp = Module(new LCredit2Decoupled(new CHIRSP(d), 4))
  val dat = Module(new LCredit2Decoupled(new CHIDAT(d), 4))
  req.io.state := txState; rsp.io.state := txState; dat.io.state := txState
  req.io.in <> cache.io.chi.tx.req; rsp.io.in <> cache.io.chi.tx.rsp; dat.io.in <> cache.io.chi.tx.dat
  debug.CacheTrace.transfer("HomeReq", req.io.out, clock, reset)
  debug.CacheTrace.transfer("HomeRsp", rsp.io.out, clock, reset)
  debug.CacheTrace.transfer("HomeDat", dat.io.out, clock, reset)
  io.downReq <> req.io.out; io.downTxRsp <> rsp.io.out; io.downTxDat <> dat.io.out
  cache.io.downReq.ready := false.B; cache.io.downTxRsp.ready := false.B; cache.io.downTxDat.ready := false.B
  when(cache.io.chi.tx.linkactivereq) { homeAck := true.B }
    .elsewhen(req.io.reclaimLCredit && rsp.io.reclaimLCredit && dat.io.reclaimLCredit) { homeAck := false.B }
  cache.io.chi.tx.linkactiveack := homeAck
  cache.io.chi.syscoack := RegNext(cache.io.chi.syscoreq, false.B)
  cache.io.chi.rxsactive := true.B; cache.io.chi.rx.linkactivereq := true.B
  val rxState = LinkState(Mux(cache.io.chi.rx.linkactiveack, LinkStates.RUN, LinkStates.ACTIVATE))
  val homeRsp = Module(new Decoupled2LCredit(new CHIRSP(d)))
  val homeDat = Module(new Decoupled2LCredit(new CHIDAT(d)))
  val homeSnp = Module(new Decoupled2LCredit(new CHISNP(d)))
  homeRsp.io.state := rxState; homeDat.io.state := rxState; homeSnp.io.state := rxState
  homeRsp.io.out <> cache.io.chi.rx.rsp; homeDat.io.out <> cache.io.chi.rx.dat; homeSnp.io.out <> cache.io.chi.rx.snp
  homeRsp.io.in <> io.downRsp; homeDat.io.in <> io.downDat; homeSnp.io.in <> io.downSnp
  debug.CacheTrace.transfer("HomeRxRsp", homeRsp.io.in, clock, reset)
  debug.CacheTrace.transfer("HomeRxDat", homeDat.io.in, clock, reset)
  debug.CacheTrace.transfer("HomeSnp", homeSnp.io.in, clock, reset)
  cache.io.downRsp.valid := false.B; cache.io.downRsp.bits := 0.U.asTypeOf(cache.io.downRsp.bits)
  cache.io.downDat.valid := false.B; cache.io.downDat.bits := 0.U.asTypeOf(cache.io.downDat.bits)
  cache.io.downSnp.valid := false.B; cache.io.downSnp.bits := 0.U.asTypeOf(cache.io.downSnp.bits)
  // Exported physical pins are passive views; only this Home owns link inputs.
}

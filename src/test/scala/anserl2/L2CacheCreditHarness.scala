package anserl2

import anserl2.compactchi._

import anserl2.chi._
import chisel3._
import chisel3.util._

/** Test-only Home link receiver for the old typed top-level test interface.
  * TX observations come from physical flits retained in credit-backed queues;
  * test ready controls the Home receiver, not any production legacy tap.
  * SPEC: IHI0050E.b §14.2.1 and §14.5.1: issued credits reserve receive space,
  * and link acknowledge remains asserted until all credits are reclaimed.
  */
class L2CacheCreditHarness(
  c: CompactChiParams = CompactChiParams(tagAliasBits = 1),
  d: ChiParams = ChiParams(),
  p: CacheParams = CacheParams(),
  sliceCount: Int = 4,
  prefetchConfig: prefetch.PrefetchConfig = prefetch.PrefetchConfig(),
  syscoAckDelay: Int = 1
) extends Module {
  require(syscoAckDelay > 0)
  val cache = Module(new L2Cache(c, d, p, sliceCount, prefetchConfig))
  val io = IO(cache.io.cloneType)
  io <> cache.io
  // Test monitor: packets already transferred or currently presented with
  // physical FLITV, distinct from later consumption of the Home receive FIFO.
  val physicalWritePackets = IO(Output(UInt(32.W)))
  val physicalDat = ChiTestWire.unpack(cache.io.chi.tx.dat.flit, new CHIDAT(d))
  val physicalTXData = IO(Output(Valid(new CHIDAT(d))))
  physicalTXData.valid := cache.io.chi.tx.dat.flitv
  physicalTXData.bits := physicalDat
  val writeFlit = cache.io.chi.tx.dat.flitv && physicalDat.opcode === 3.U
  val writePacketCount = RegInit(0.U(32.W))
  when (writeFlit) { writePacketCount := writePacketCount + 1.U }
  physicalWritePackets := writePacketCount + writeFlit.asUInt

  val homeAck = RegInit(false.B)
  val state = Wire(new LinkState)
  state.state := MuxLookup(Cat(cache.io.chi.tx.linkactivereq, homeAck), LinkStates.STOP)(Seq(
    "b10".U -> LinkStates.ACTIVATE,
    "b11".U -> LinkStates.RUN,
    "b01".U -> LinkStates.DEACTIVATE))
  val reqRx = Module(new LCredit2Decoupled(new CHIREQ(d), 1, blocking = true))
  val rspRx = Module(new LCredit2Decoupled(new CHIRSP(d), 1, blocking = true))
  val datRx = Module(new LCredit2Decoupled(new CHIDAT(d), 1, blocking = true))
  reqRx.io.in <> cache.io.chi.tx.req
  rspRx.io.in <> cache.io.chi.tx.rsp
  datRx.io.in <> cache.io.chi.tx.dat
  reqRx.io.state := state
  rspRx.io.state := state
  datRx.io.state := state
  io.downReq <> reqRx.io.out
  io.downTxRsp <> rspRx.io.out
  io.downTxDat <> datRx.io.out
  cache.io.downReq.ready := false.B
  cache.io.downTxRsp.ready := false.B
  cache.io.downTxDat.ready := false.B
  when (cache.io.chi.tx.linkactivereq) {
    homeAck := true.B
  }.elsewhen (reqRx.io.reclaimLCredit && rspRx.io.reclaimLCredit && datRx.io.reclaimLCredit) {
    homeAck := false.B
  }
  cache.io.chi.tx.linkactiveack := homeAck
  // SPEC: IHI0050E.b §15.2: the Home follows the four-phase coherency request.
  // Home response delay is a fixture choice, not a CHI-mandated latency.
  val homeSyscoack = (0 until syscoAckDelay).foldLeft(cache.io.chi.syscoreq) {
    (request, _) => RegNext(request, false.B)
  }
  val physicalSYSCOACK = IO(Output(Bool()))
  physicalSYSCOACK := homeSyscoack
  cache.io.chi.syscoack := homeSyscoack
  cache.io.chi.rxsactive := true.B
  cache.io.chi.rx.linkactivereq := true.B
  val rxState = LinkState(Mux(cache.io.chi.rx.linkactiveack, LinkStates.RUN, LinkStates.ACTIVATE))
  val homeReqRsp = Module(new Decoupled2LCredit(new CHIRSP(d)))
  val homeReqDat = Module(new Decoupled2LCredit(new CHIDAT(d)))
  val homeReqSnp = Module(new Decoupled2LCredit(new CHISNP(d)))
  homeReqRsp.io.state := rxState
  homeReqDat.io.state := rxState
  homeReqSnp.io.state := rxState
  homeReqRsp.io.out <> cache.io.chi.rx.rsp
  homeReqDat.io.out <> cache.io.chi.rx.dat
  homeReqSnp.io.out <> cache.io.chi.rx.snp
  val physicalRXData = IO(Output(Valid(new CHIDAT(d))))
  physicalRXData.valid := homeReqDat.io.out.flitv
  physicalRXData.bits := ChiTestWire.unpack(homeReqDat.io.out.flit, new CHIDAT(d))
  homeReqRsp.io.in <> io.downRsp
  homeReqSnp.io.in <> io.downSnp
  // Preserve the legacy stimulus's consumption gap in this compatibility
  // fixture. Back-to-back physical RX is tested separately without this gap.
  val mmioData = io.downDat.bits.txnID(d.txnIdBits - 1)
  val datGap = RegNext(homeReqDat.io.in.fire && mmioData, false.B)
  val holdMMIO = datGap && mmioData
  homeReqDat.io.in.valid := io.downDat.valid && !holdMMIO
  homeReqDat.io.in.bits := io.downDat.bits
  io.downDat.ready := homeReqDat.io.in.ready && !holdMMIO
  cache.io.downRsp.valid := false.B
  cache.io.downRsp.bits := 0.U.asTypeOf(cache.io.downRsp.bits)
  cache.io.downDat.valid := false.B
  cache.io.downDat.bits := 0.U.asTypeOf(cache.io.downDat.bits)
  cache.io.downSnp.valid := false.B
  cache.io.downSnp.bits := 0.U.asTypeOf(cache.io.downSnp.bits)
}

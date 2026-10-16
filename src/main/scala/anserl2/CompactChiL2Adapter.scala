package anserl2

import anserl2.compactchi.CompactChiRequesterIO
import chisel3._
import chisel3.util._

/** Structural adapter from the reusable Requester port to AnserL2's ports.
  * It introduces no storage, changes no IDs and does not arbitrate requests.
  * vaddr and prefetch sidebands are supplied separately by the integrating Core.
  */
class CompactChiL2Adapter(c: CompactChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val requester = Flipped(new CompactChiRequesterIO(c, p.wayBits))
    val req = Decoupled(new CCHIREQ(c, p))
    val evt = Decoupled(new CCHIEVT(c, p))
    val upRspIn = Decoupled(new CCHIRXRSPFlit(c))
    val upDatIn = Decoupled(new CCHIRXDATFlit(c))
    val upRsp = Flipped(Decoupled(new CCHITXRSPFlit(c)))
    val upDat = Flipped(Decoupled(new CCHITXDATFlit(c)))
    val upSnp = Flipped(Decoupled(new CCHISNPFlit(c)))
  })
  io.req <> io.requester.req
  io.evt <> io.requester.evt
  io.upRspIn <> io.requester.txRsp
  io.upDatIn <> io.requester.txDat
  io.requester.rxRsp <> io.upRsp
  io.requester.rxDat <> io.upDat
  io.requester.rxSnp <> io.upSnp
}

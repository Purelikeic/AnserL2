package anserl2.prefetch

import anserl2.{CacheParams, ProtocolWidths}
import chisel3._

object PrefetchSource {
  val None = 0
  val VBOP = 1
  val PBOP = 2
  val External = 3
}

/** MainPipe training snapshot. Compact demand classification replaces the TL
  * needHint training qualification; it does not implement early Hint scheduling.
  * Only cacheable demand misses or hits on prefetched blocks enter learning. */
class PrefetchTrain(p: CacheParams) extends Bundle {
  val address = UInt(p.addrBits.W)
  val vaddr = UInt(ProtocolWidths.vaddr.W)
  val needT = Bool()
  val source = UInt(ProtocolWidths.nodeId.W)
  val hit = Bool()
  val prefetched = Bool()
  val prefetchSource = UInt(2.W)
  val requestSource = UInt(4.W)
  val demand = Bool()
  val traceTag = Bool()
}

class PrefetchRequest(p: CacheParams) extends Bundle {
  val address = UInt(p.addrBits.W)
  val vaddr = UInt(ProtocolWidths.vaddr.W)
  val needT = Bool()
  val source = UInt(ProtocolWidths.nodeId.W)
  val prefetchSource = UInt(2.W)
  val traceTag = Bool()
}

/** Terminal feedback from the local Stash lifecycle. CPL2's teacher tables use
  * delayed training addresses, not response-hit score bonuses. Feedback must not
  * silently change the best-offset learning algorithm. */
class PrefetchResponse(p: CacheParams) extends Bundle {
  val address = UInt(p.addrBits.W)
  val vaddr = UInt(ProtocolWidths.vaddr.W)
  val prefetchSource = UInt(2.W)
  val denied = Bool()
  val traceTag = Bool()
}

class TranslationRequest extends Bundle {
  val vaddr = UInt(ProtocolWidths.vaddr.W)
  val id = UInt(4.W)
}
class TranslationResponse(p: CacheParams) extends Bundle {
  val address = UInt(p.addrBits.W)
  val id = UInt(4.W)
  val miss = Bool()
  val fault = Bool()
  val uncacheable = Bool()
}

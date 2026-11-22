package anserl2.compactchi

import chisel3._
import chisel3.util.Decoupled

/** Places the refill bridge, the evict bridge and the writeback path side by side.
  *
  * Each bridge keeps its own transaction table, so the refill scoreboard owns
  * the CHI txnIDs below refillEntries, the evict table owns the IDs
  * [idBase, idBase + evictEntries) and the single writeback entry owns
  * idBase + evictEntries. The guard idBase >= refillEntries keeps the refill and
  * evict ranges apart, and the writeback base is checked against the txnID field
  * so an outstanding WriteBackFull can never alias another table.
  *
  * The three paths share one downstream RSP port. TlUpstreamRspDemux routes that
  * response to the child owning its txnID, and only the selected child's ready
  * reaches the port; an unsupported txnID leaves rsp.ready low. The demux is
  * given the same ID layout as the children, including the writeback base
  * idBase + evictEntries.
  *
  * Apart from that response routing every port is wired straight to the matching
  * child port: no request arbitration, no shared capture and no shared free. A
  * request or a data beat presented to one bridge never reaches another, and no
  * bridge's request ready depends on another's state.
  */
class TlUpstreamBridge(
  c: CompactChiParams,
  refillEntries: Int = 4,
  evictEntries: Int = 4,
  idBase: Int = 4,
  sourceBits: Int = 16,
  fullLineAcquirePerm: Boolean = false
) extends Module {
  require(refillEntries >= 1 && evictEntries >= 1 && idBase >= refillEntries)
  require(idBase + evictEntries <= (1 << c.txnIdBits))
  // The writeback sits right above the evict table, so its CHI txnID must still
  // fit the txnID field.
  require(idBase + evictEntries + 1 <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val refillReq = Flipped(Decoupled(new TlRefillTxnReq(sourceBits)))
    val refillChi = Decoupled(new TlRefillTxnOut(c))
    val refillDat = Flipped(Decoupled(new TlRefillGrantReq(c)))
    val refillGrantOut = Decoupled(new TlRefillGrantOut(c, sourceBits))
    /** Dataless TileLink Grant; refillGrantOut is the GrantData return. */
    val refillGrant = Decoupled(new TlRefillCompGrantOut(c, sourceBits))
    val refillAckIn = Flipped(Decoupled(new TlRefillCompAckReq(c)))
    val refillCompAck = Decoupled(new TlRefillCompAckOut(c))
    val evictReq = Flipped(Decoupled(new TlEvictTxnReq(sourceBits)))
    val evictChi = Decoupled(new TlEvictTxnOut(c))
    val evictReleaseAck = Decoupled(new TlEvictAckOut(sourceBits))
    val wbReq = Flipped(Decoupled(new TlWriteBackTxnReq(sourceBits)))
    val wbChi = Decoupled(new TlWriteBackTxnOut(c))
    val wbDatIn = Flipped(Decoupled(new TlCopyBackBufIn(c)))
    val wbDatOut = Decoupled(new TlCopyBackBufOut(c))
    /** TileLink ReleaseAck for the single WriteBackFull's ReleaseData. */
    val wbReleaseAck = Decoupled(new TlEvictAckOut(sourceBits))
    /** One downstream RSP, routed by txnID to the child that owns it. */
    val rsp = Flipped(Decoupled(new TlCompactChiRsp(c)))
  })

  val refill = Module(new TlRefillBridge(c, refillEntries, sourceBits, fullLineAcquirePerm))
  val evict = Module(new TlEvictBridge(c, evictEntries, idBase, sourceBits))
  val writeback = Module(new TlWriteBackOne(c, writeBase = idBase + evictEntries, sourceBits = sourceBits))
  // The demux default writeBase is 8, so the bridge base is always passed.
  val rspDemux =
    Module(new TlUpstreamRspDemux(c, refillEntries, evictEntries, idBase, writeBase = idBase + evictEntries))

  refill.io.req <> io.refillReq
  io.refillChi <> refill.io.chi
  refill.io.dat <> io.refillDat
  io.refillGrantOut <> refill.io.grantOut
  io.refillGrant <> refill.io.grant
  refill.io.ackIn <> io.refillAckIn
  io.refillCompAck <> refill.io.compAck

  evict.io.req <> io.evictReq
  io.evictChi <> evict.io.chi
  io.evictReleaseAck <> evict.io.releaseAck

  writeback.io.req <> io.wbReq
  io.wbChi <> writeback.io.chi
  writeback.io.datIn <> io.wbDatIn
  io.wbDatOut <> writeback.io.datOut
  io.wbReleaseAck <> writeback.io.releaseAck

  // One downstream response, routed to the owner of its txnID. The refill
  // bridge keeps its own CompData-versus-Comp priority behind this port.
  rspDemux.io.in <> io.rsp
  refill.io.rsp <> rspDemux.io.refill
  evict.io.rsp <> rspDemux.io.evict
  writeback.io.rsp <> rspDemux.io.writeback
}

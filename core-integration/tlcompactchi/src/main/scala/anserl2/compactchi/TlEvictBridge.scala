package anserl2.compactchi

import chisel3._
import chisel3.util.Decoupled

/** Joins the evict transaction table and the ReleaseAck return into one module.
  *
  * The transaction table owns the entries; the ReleaseAck child reads them
  * through txn.io.entry. Only an accepted Comp releases an entry, and that
  * free reaches the table in the same cycle so a waiting Release can reuse the
  * slot. A refused or stalled Comp frees nothing.
  */
class TlEvictBridge(
  c: CompactChiParams,
  entries: Int = 4,
  idBase: Int = 4,
  sourceBits: Int = 16
) extends Module {
  require(entries >= 1 && idBase >= 0)
  require(idBase + entries <= (1 << c.txnIdBits))
  require(sourceBits >= 1)

  val io = IO(new Bundle {
    val req = Flipped(Decoupled(new TlEvictTxnReq(sourceBits)))
    val chi = Decoupled(new TlEvictTxnOut(c))
    val rsp = Flipped(Decoupled(new TlEvictAckReq(c)))
    val releaseAck = Decoupled(new TlEvictAckOut(sourceBits))
  })

  val txn = Module(new TlEvictTxn(c, entries, idBase, sourceBits))
  val ack = Module(new TlEvictAck(c, entries, idBase, sourceBits))

  txn.io.in <> io.req
  io.chi <> txn.io.out

  ack.io.in <> io.rsp
  ack.io.entry := txn.io.entry
  io.releaseAck <> ack.io.out

  // The accepted Comp is the only event that releases an entry.
  txn.io.free := ack.io.free
}

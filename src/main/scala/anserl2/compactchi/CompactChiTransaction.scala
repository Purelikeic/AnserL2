package anserl2.compactchi

import anserl2._
import chisel3._

/** Normalized obligations of one internal cache transaction. */
class CompactChiTransactionClass extends Bundle {
  val isRequest = Bool()
  val isSnoop = Bool()
  val isCmo = Bool()
  val isRead = Bool()
  val isStash = Bool()
  val needsDownstreamTxReq = Bool()
  val needsDownstreamData = Bool()
  val needsUpstreamCompData = Bool()
  val needsUpstreamCompAck = Bool()
  val needsVictimReq = Bool()
}

/** Classifies transaction obligations at the Compact CHI/cache boundary. */
object CompactChiTransaction {
  def classify(task: TaskBundle, dir: DirResult): CompactChiTransactionClass = {
    val result = Wire(new CompactChiTransactionClass)
    result := 0.U.asTypeOf(new CompactChiTransactionClass)
    val isSnoop = task.channel === TaskChannel.Snp
    val isCmo = InternalOpcode.isCmo(task.opcode)
    val isRead = InternalOpcode.isRead(task.opcode)
    val isStash = InternalOpcode.isStash(task.opcode)
    val isMakeUnique = task.opcode === InternalOpcode.MakeUnique
    val needsTxReq = !task.cmoAll &&
      (!isSnoop && (!dir.hit ||
        ((task.opcode === InternalOpcode.ReadUnique || isMakeUnique) &&
          dir.meta.state === CacheState.SC)) || isCmo)
    val needsData = !isSnoop && !isCmo && !isMakeUnique

    result.isRequest := task.channel === TaskChannel.Req
    result.isSnoop := isSnoop
    result.isCmo := isCmo
    result.isRead := isRead
    result.isStash := isStash
    result.needsDownstreamTxReq := needsTxReq
    result.needsDownstreamData := needsData
    result.needsUpstreamCompData := needsData && isRead
    result.needsUpstreamCompAck := InternalOpcode.needsCompAck(task.opcode)
    result.needsVictimReq := task.sendVictimReq || task.sendVictimData
    result
  }
}

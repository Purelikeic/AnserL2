package anserl2

import chisel3._

/**
  * Parallel sub-transaction progress bitmap for one MSHR entry (MSHR doc 4.1).
  * The bitmap is false-as-valid: 1 means the sub-transaction is not needed or
  * already complete, 0 means it is still pending. s_* bits track transmissions
  * this entry must perform, w_* bits track responses it must receive.
  */
class MSHRState extends Bundle {
  // schedule: 1 = sent or not needed
  val s_acquire = Bool() // downstream request sent
  val s_rsnoop = Bool()  // replace/alias/CMO-induced upstream Snoop sent
  val s_psnoop = Bool()  // downstream-Snoop-induced upstream Snoop sent
  val s_release = Bool() // downstream victim writeback request sent
  val s_snpresp = Bool() // downstream Snoop response sent
  val s_refill = Bool()  // upstream CompData/Comp response sent
  val s_retry = Bool()   // refill retry rescheduled
  val s_rcompack = Bool() // downstream read-transaction CompAck sent
  val s_wcompack = Bool() // downstream write-transaction CompAck sent
  val s_cbwrdata = Bool() // downstream CopyBackWrData sent
  val s_reissue = Bool() // first allowRetry=1 acquire sent
  val s_dct = Bool()     // forwarded-Snoop DCT CompData sent
  val s_cmoresp = Bool() // CompCMO sent
  val s_cmometaw = Bool() // CMO compensating directory meta write done

  // wait: 1 = received or not needed
  val w_rsnoopackfirst = Bool()
  val w_rsnoopacklast = Bool()
  val w_psnoopackfirst = Bool()
  val w_psnoopacklast = Bool()
  val w_grantfirst = Bool()
  val w_grantlast = Bool()
  val w_grant = Bool()
  val w_releaseack = Bool() // downstream CompDBIDResp for the writeback
  val w_replResp = Bool()   // replacement result received or not needed

  def noSchedule: Bool = s_refill && s_snpresp && s_release && s_rcompack &&
    s_wcompack && s_cbwrdata && s_reissue && s_dct && s_cmoresp && s_cmometaw
  def noWait: Bool = w_rsnoopacklast && w_psnoopacklast && w_grantlast && w_grant &&
    w_releaseack && w_replResp
  def willFree: Bool = noSchedule && noWait
}

object MSHRState {
  /** Every sub-transaction done: the idle value and the allocation baseline. */
  def allDone: MSHRState = {
    val s = Wire(new MSHRState)
    s.elements.foreach(_._2 := true.B)
    s
  }

  private def isFwdedSnoop(opcode: UInt): Bool =
    opcode === DownstreamSnoopOpcode.SnpSharedFwd ||
      opcode === DownstreamSnoopOpcode.SnpCleanFwd ||
      opcode === DownstreamSnoopOpcode.SnpOnceFwd ||
      opcode === DownstreamSnoopOpcode.SnpNotSharedDirtyFwd ||
      opcode === DownstreamSnoopOpcode.SnpPreferUniqueFwd ||
      opcode === DownstreamSnoopOpcode.SnpUniqueFwd

  /**
    * Initial bitmap for an allocated entry (MSHR doc 4.1/4.3). Bits stay 1 for
    * sub-transactions the transaction class never performs. A downstream
    * request is pending only for cacheable misses, permission upgrades, and
    * CMO; only requests that return data (reads and stashes) wait for data
    * beats, and only those read responses need a downstream CompAck.
    */
  def allocState(task: TaskBundle, dir: DirResult): MSHRState = {
    val s = allDone
    val isSnoop = task.channel === TaskChannel.Snp
    val isCmo = InternalOpcode.isCmo(task.opcode)
    val isMakeUnique = task.opcode === InternalOpcode.MakeUnique
    val wantsDownstreamReq = !task.cmoAll && (!isSnoop && (!dir.hit ||
      ((task.opcode === InternalOpcode.ReadUnique || isMakeUnique) &&
        dir.meta.state === CacheState.SC)) || isCmo)
    val wantsDataBeats = !isSnoop && !isCmo && !isMakeUnique
    val probesClient = dir.hit && dir.meta.client &&
      (isSnoop || InternalOpcode.isRead(task.opcode) || isMakeUnique || isCmo)
    val dirtyCmoVictim = isCmo && task.opcode =/= InternalOpcode.MakeInvalid &&
      dir.hit && dir.meta.state === CacheState.UD
    val cmoRelease = isCmo && dir.hit && dir.meta.state =/= CacheState.I &&
      (task.opcode === InternalOpcode.CleanInvalid || dirtyCmoVictim)

    s.s_acquire := !wantsDownstreamReq
    s.s_reissue := !wantsDownstreamReq
    s.s_refill := isSnoop || isCmo
    s.s_snpresp := !isSnoop
    s.s_dct := !(isSnoop && isFwdedSnoop(task.chiOpcode))
    s.s_cmoresp := !isCmo
    s.s_cmometaw := task.opcode =/= InternalOpcode.CleanShared || !dir.hit
    s.s_rsnoop := !(probesClient && !isSnoop)
    s.s_psnoop := !(probesClient && isSnoop)
    s.w_rsnoopackfirst := !(probesClient && !isSnoop)
    s.w_rsnoopacklast := !(probesClient && !isSnoop)
    s.w_psnoopackfirst := !(probesClient && isSnoop)
    s.w_psnoopacklast := !(probesClient && isSnoop)
    s.w_grantfirst := !(wantsDownstreamReq && wantsDataBeats)
    s.w_grantlast := !(wantsDownstreamReq && wantsDataBeats)
    s.w_grant := !wantsDownstreamReq
    // Every downstream request that completes with Comp/CompData needs a
    // CompAck; CMO requests and victim writebacks run with ExpCompAck=0.
    s.s_rcompack := !(wantsDownstreamReq && !isCmo)
    s.w_replResp := isSnoop || isCmo || dir.hit
    s.s_release := !cmoRelease
    s.w_releaseack := !cmoRelease
    s.s_cbwrdata := !dirtyCmoVictim
    s
  }
}

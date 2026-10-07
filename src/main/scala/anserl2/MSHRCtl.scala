package anserl2

import chisel3._
import chisel3.util._

/**
  * MSHR allocation table and the address/way information broadcast to ingress
  * logic. Each entry keeps its task, directory snapshot, and the MSHRState
  * progress bitmap; data lives in RefillBuffer/WriteBackBuffer, keyed by the
  * entry id. Auxiliary context registers (beat masks, response routing,
  * retry context) follow the MSHR doc storage organization.
  */
class MSHRCtl(c: CompactChiParams, d: ChiParams, p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val mshrAlloc_s3 = Flipped(Valid(new MSHRRequest(p)))
    val mshrAllocPtr = Output(UInt(p.mshrBits.W))
    val free = Input(Vec(p.mshrCount, Bool()))
    val msInfo = Output(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
    val chiTXREQTask = Decoupled(new TaskBundle(p))
    val chiTXRSP = Decoupled(new CHIRSPFlit(d))
    val chiRXRSP = Input(Valid(new CHIDownstreamResp(d)))
    val chiRXDAT = Input(Valid(new CHIDownstreamData(d)))
    val replResp = Input(Valid(new ReplacerResult(p)))
    val mshrTask = Decoupled(new TaskBundle(p))
    val aMergeTask = Input(Valid(new AMergeTask(p)))
    val refillWrite = Output(Valid(new MSHRBufWrite(p)))
    val cchiSnoopTask = Decoupled(new CCHISnoopTask(c))
    val snpResp = Input(Valid(new CCHISnoopResp(c)))
    val snpDataResp = Input(Valid(new CCHIDataResp(c)))
    val upRespInfo = Input(Vec(p.mshrCount, Valid(new UpstreamRespInfo(p))))
    val victimDataReady = Input(Valid(UInt(p.mshrBits.W)))
    val victimReleaseDone = Input(Valid(UInt(p.mshrBits.W)))
    val count = Output(UInt(Widths.index(p.mshrCount + 1).W))
    val block = Output(new BlockInfo)
  })

  val validReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val taskReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U.asTypeOf(new TaskBundle(p)))))
  val dirReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U.asTypeOf(new DirResult(p)))))
  val stateReg = RegInit(VecInit(Seq.fill(p.mshrCount)(MSHRState.allDone)))

  // Auxiliary context (MSHR doc 5): beat masks, response routing, retry and
  // victim bookkeeping. None of these are progress bits.
  val dataMaskReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(p.beatCount.W))))
  val snoopDataMaskReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(p.beatCount.W))))
  val victimPendingReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimReleasedReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimDataReadyReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimTgtReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.nodeIdBits.W))))
  val victimTxnReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.dbidBits.W))))
  val rcompackTgtReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.nodeIdBits.W))))
  val rcompackTxnReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.dbidBits.W))))
  val retryPendingReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val reissueArmedReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val retrySrcReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.nodeIdBits.W))))
  val retryPCrdReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(4.W))))
  val mergeReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  // The requester's alias differs from the alias the client last used: the
  // probe must invalidate the stale alias, not downgrade it (MSHR doc: the
  // alias-induced Snoop is one of the s_rsnoop causes).
  val aliasMismatchReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val deniedReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val corruptReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  // Latch of the MainPipe replay completion pulse (Plan 5.1: an MSHR must not
  // release before its MainPipe replay completed).
  val replayDoneReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))

  val releaseNow = Wire(Vec(p.mshrCount, Bool()))
  for (i <- 0 until p.mshrCount) {
    // Documented release rule (MSHR doc 4.8): every schedule and wait bit
    // done, and the MainPipe replay completion latched (Plan 5.1).
    releaseNow(i) := validReg(i) && stateReg(i).willFree &&
      !victimPendingReg(i) && (replayDoneReg(i) || io.free(i))
  }
  val available = VecInit((0 until p.mshrCount).map(i => !validReg(i) || releaseNow(i)))
  val hasAvailable = available.asUInt.orR
  val allocPtr = PriorityEncoder(available)
  io.mshrAllocPtr := allocPtr

  val allocTask = io.mshrAlloc_s3.bits.task
  val allocDir = io.mshrAlloc_s3.bits.dirResult
  when (io.mshrAlloc_s3.valid && hasAvailable) {
    validReg(allocPtr) := true.B
    taskReg(allocPtr) := allocTask
    dirReg(allocPtr) := allocDir
    stateReg(allocPtr) := MSHRState.allocState(allocTask, allocDir)
    dataMaskReg(allocPtr) := 0.U
    snoopDataMaskReg(allocPtr) := 0.U
    victimPendingReg(allocPtr) := false.B
    victimReleasedReg(allocPtr) := false.B
    victimDataReadyReg(allocPtr) := false.B
    victimTgtReg(allocPtr) := 0.U
    victimTxnReg(allocPtr) := 0.U
    rcompackTgtReg(allocPtr) := 0.U
    rcompackTxnReg(allocPtr) := 0.U
    retryPendingReg(allocPtr) := false.B
    reissueArmedReg(allocPtr) := false.B
    mergeReg(allocPtr) := false.B
    aliasMismatchReg(allocPtr) := allocDir.hit && allocDir.meta.client &&
      allocDir.meta.alias =/= allocTask.alias
    deniedReg(allocPtr) := false.B
    corruptReg(allocPtr) := false.B
    replayDoneReg(allocPtr) := false.B
    when (InternalOpcode.isCmo(allocTask.opcode) &&
      allocTask.opcode =/= InternalOpcode.MakeInvalid &&
      allocDir.meta.state === CacheState.UD) {
      victimPendingReg(allocPtr) := true.B
    }
  }
  for (i <- 0 until p.mshrCount) {
    when (validReg(i) && io.free(i) &&
      !(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U)) {
      replayDoneReg(i) := true.B
    }
    when (releaseNow(i) && !(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U)) {
      validReg(i) := false.B
      stateReg(i) := MSHRState.allDone
      dataMaskReg(i) := 0.U
      snoopDataMaskReg(i) := 0.U
      victimPendingReg(i) := false.B
      victimReleasedReg(i) := false.B
      victimDataReadyReg(i) := false.B
      victimTgtReg(i) := 0.U
      victimTxnReg(i) := 0.U
      rcompackTgtReg(i) := 0.U
      rcompackTxnReg(i) := 0.U
      retryPendingReg(i) := false.B
      reissueArmedReg(i) := false.B
      mergeReg(i) := false.B
      aliasMismatchReg(i) := false.B
      deniedReg(i) := false.B
      corruptReg(i) := false.B
      replayDoneReg(i) := false.B
    }
  }

  when (io.aMergeTask.valid) {
    assert(validReg(io.aMergeTask.bits.id), "prefetch merge targets an invalid MSHR")
    taskReg(io.aMergeTask.bits.id) := io.aMergeTask.bits.task
    mergeReg(io.aMergeTask.bits.id) := true.B
  }

  val rxDataInRange = io.chiRXDAT.bits.txnID < p.mshrCount.U
  val rxId = io.chiRXDAT.bits.txnID(p.mshrBits - 1, 0)
  val rxDataMatch = io.chiRXDAT.valid && rxDataInRange && validReg(rxId)
  val rxDataBeatValid = io.chiRXDAT.bits.dataID === 0.U || io.chiRXDAT.bits.dataID === 2.U
  val rxDataBeatMask = Mux(io.chiRXDAT.bits.dataID === 2.U, 2.U, 1.U)

  io.refillWrite.valid := rxDataMatch && rxDataBeatValid
  io.refillWrite.bits.id := rxId
  io.refillWrite.bits.beatMask := rxDataBeatMask
  for (beat <- 0 until p.beatCount) {
    io.refillWrite.bits.data.data(beat) := io.chiRXDAT.bits.data
  }

  when (rxDataMatch && rxDataBeatValid) {
    val nextMask = dataMaskReg(rxId) | rxDataBeatMask
    dataMaskReg(rxId) := nextMask
    deniedReg(rxId) := deniedReg(rxId) || io.chiRXDAT.bits.respErr === CompactChiRespErr.NDERR
    corruptReg(rxId) := corruptReg(rxId) || io.chiRXDAT.bits.respErr === CompactChiRespErr.DERR
    stateReg(rxId).w_grantfirst := true.B
    when (nextMask === Fill(p.beatCount, 1.U(1.W))) {
      stateReg(rxId).w_grantlast := true.B
    }
    // CompData embeds the completion; DataSepResp beats only carry data.
    when (io.chiRXDAT.bits.opcode === DownstreamDataOpcode.CompData) {
      stateReg(rxId).w_grant := true.B
      // CompAck routes from the DAT flit: TgtID=HomeNID, TxnID=DBID.
      rcompackTgtReg(rxId) := io.chiRXDAT.bits.homeNID
      rcompackTxnReg(rxId) := io.chiRXDAT.bits.dbID
    }
  }
  assert(!(io.chiRXDAT.valid && rxDataInRange && !validReg(rxId)),
    "downstream data response targets an unallocated MSHR")

  val rxRspInRange = io.chiRXRSP.bits.txnID < p.mshrCount.U
  val rxRspId = io.chiRXRSP.bits.txnID(p.mshrBits - 1, 0)
  when (io.chiRXRSP.valid && rxRspInRange && validReg(rxRspId)) {
    deniedReg(rxRspId) := deniedReg(rxRspId) ||
      io.chiRXRSP.bits.respErr === CompactChiRespErr.NDERR
    corruptReg(rxRspId) := corruptReg(rxRspId) ||
      io.chiRXRSP.bits.respErr === CompactChiRespErr.DERR
    when (io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.RespSepData) {
      // Completion half of a separated response: CompAck routes from RSP.
      stateReg(rxRspId).w_grant := true.B
      rcompackTgtReg(rxRspId) := io.chiRXRSP.bits.srcID
      rcompackTxnReg(rxRspId) := io.chiRXRSP.bits.dbID
    }
    when (io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.Comp) {
      when (!stateReg(rxRspId).w_grant) {
        // Read/CMO completion: no data follows, CompAck routes from RSP.
        stateReg(rxRspId).w_grantfirst := true.B
        stateReg(rxRspId).w_grantlast := true.B
        stateReg(rxRspId).w_grant := true.B
        rcompackTgtReg(rxRspId) := io.chiRXRSP.bits.srcID
        rcompackTxnReg(rxRspId) := io.chiRXRSP.bits.dbID
      }.elsewhen (stateReg(rxRspId).s_release && !stateReg(rxRspId).w_releaseack) {
        // Comp completing a clean-victim Evict: Evict sends no CompAck.
        stateReg(rxRspId).w_releaseack := true.B
      }
    }
    when (io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.CompDBIDResp) {
      assert(stateReg(rxRspId).s_release,
        "CompDBIDResp for a victim writeback that was never requested")
      when (stateReg(rxRspId).s_release) {
        stateReg(rxRspId).w_releaseack := true.B
        victimTgtReg(rxRspId) := io.chiRXRSP.bits.srcID
        victimTxnReg(rxRspId) := io.chiRXRSP.bits.dbID
      }
    }
    when (io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.RetryAck) {
      retryPendingReg(rxRspId) := true.B
      retrySrcReg(rxRspId) := io.chiRXRSP.bits.srcID
      retryPCrdReg(rxRspId) := io.chiRXRSP.bits.pCrdType
    }
  }
  assert(!(io.chiRXRSP.valid && rxRspInRange && !validReg(rxRspId)),
    "downstream response targets an unallocated MSHR")
  when (io.chiRXRSP.valid && io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.PCrdGrant) {
    for (i <- 0 until p.mshrCount) {
      when (validReg(i) && retryPendingReg(i) &&
        retrySrcReg(i) === io.chiRXRSP.bits.srcID &&
        retryPCrdReg(i) === io.chiRXRSP.bits.pCrdType) {
        retryPendingReg(i) := false.B
        reissueArmedReg(i) := true.B
        stateReg(i).s_acquire := false.B
        stateReg(i).s_reissue := false.B
      }
    }
  }

  val compAckCandidates = VecInit((0 until p.mshrCount).map(i =>
    validReg(i) && !stateReg(i).s_rcompack && stateReg(i).w_grant &&
      stateReg(i).w_grantlast))
  val compAckValid = compAckCandidates.asUInt.orR
  val compAckId = PriorityEncoder(compAckCandidates)
  io.chiTXRSP.valid := compAckValid
  io.chiTXRSP.bits.txnID := rcompackTxnReg(compAckId)
  io.chiTXRSP.bits.srcID := 0.U
  io.chiTXRSP.bits.tgtID := rcompackTgtReg(compAckId)
  io.chiTXRSP.bits.opcode := DownstreamResponseOpcode.CompAck
  io.chiTXRSP.bits.dbID := 0.U
  io.chiTXRSP.bits.respErr := 0.U
  io.chiTXRSP.bits.resp := 0.U
  io.chiTXRSP.bits.fwdState := 0.U
  io.chiTXRSP.bits.pCrdType := 0.U
  io.chiTXRSP.bits.traceTag := false.B
  when (io.chiTXRSP.fire) {
    stateReg(compAckId).s_rcompack := true.B
  }

  // The reverse-Snoop need is decided at allocation (s_rsnoop/s_psnoop): an
  // entry probes L1D only when the directory snapshot shows the client holds
  // the line itself.
  val snoopCandidates = VecInit((0 until p.mshrCount).map(i =>
    validReg(i) && (!stateReg(i).s_rsnoop || !stateReg(i).s_psnoop)))
  val snoopValid = snoopCandidates.asUInt.orR
  val snoopId = PriorityEncoder(snoopCandidates)
  val invalidatingSnoop = aliasMismatchReg(snoopId) ||
    taskReg(snoopId).channel === TaskChannel.Req &&
    (taskReg(snoopId).opcode === InternalOpcode.ReadUnique ||
      taskReg(snoopId).opcode === InternalOpcode.MakeUnique ||
      taskReg(snoopId).opcode === InternalOpcode.CleanInvalid ||
      taskReg(snoopId).opcode === InternalOpcode.MakeInvalid) ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpUnique ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpUniqueFwd ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpCleanInvalid ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpMakeInvalid ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpMakeInvalidStash
  // CleanShared probes the client with SnpToClean: the copy stays shared
  // but must lose its dirty state (manual Snoop set: SnpToClean).
  val cleanSharedSnoop = taskReg(snoopId).opcode === InternalOpcode.CleanShared
  val snoopBlockedByResp = io.upRespInfo.map(info => info.valid &&
    info.bits.set === taskReg(snoopId).set && info.bits.tag === taskReg(snoopId).tag)
    .reduce(_ || _)
  io.cchiSnoopTask.valid := snoopValid && !snoopBlockedByResp
  io.cchiSnoopTask.bits.address := Cat(taskReg(snoopId).tag, taskReg(snoopId).set,
    0.U(p.lineOffsetBits.W))
  io.cchiSnoopTask.bits.chiOpcode := Mux(invalidatingSnoop,
    CompactChiOpcode.Snp.SnpToInvalid,
    Mux(cleanSharedSnoop, CompactChiOpcode.Snp.SnpToClean,
      CompactChiOpcode.Snp.SnpToShared))
  io.cchiSnoopTask.bits.targetID := 0.U
  io.cchiSnoopTask.bits.snoopTxnID := snoopId
  when (io.cchiSnoopTask.fire) {
    when (taskReg(snoopId).channel === TaskChannel.Snp) {
      stateReg(snoopId).s_psnoop := true.B
    }.otherwise {
      stateReg(snoopId).s_rsnoop := true.B
    }
  }

  val snpRespInRange = io.snpResp.bits.txnID < p.mshrCount.U
  val snpRespId = io.snpResp.bits.txnID(p.mshrBits - 1, 0)
  when (io.snpResp.valid && snpRespInRange && validReg(snpRespId)) {
    when (taskReg(snpRespId).channel === TaskChannel.Snp) {
      stateReg(snpRespId).w_psnoopackfirst := true.B
      stateReg(snpRespId).w_psnoopacklast := true.B
    }.otherwise {
      stateReg(snpRespId).w_rsnoopackfirst := true.B
      stateReg(snpRespId).w_rsnoopacklast := true.B
    }
  }
  val snpDataInRange = io.snpDataResp.bits.txnID < p.mshrCount.U
  val snpDataId = io.snpDataResp.bits.txnID(p.mshrBits - 1, 0)
  val snpDataBeatValid = io.snpDataResp.bits.dataID < p.beatCount.U
  val snpDataBeatMask = UIntToOH(io.snpDataResp.bits.dataID, p.beatCount)
  when (io.snpDataResp.valid && snpDataInRange && snpDataBeatValid && validReg(snpDataId)) {
    val nextMask = snoopDataMaskReg(snpDataId) | snpDataBeatMask
    snoopDataMaskReg(snpDataId) := nextMask
    when (taskReg(snpDataId).channel === TaskChannel.Snp) {
      stateReg(snpDataId).w_psnoopackfirst := true.B
      when (nextMask === Fill(p.beatCount, 1.U(1.W))) {
        stateReg(snpDataId).w_psnoopacklast := true.B
      }
    }.otherwise {
      stateReg(snpDataId).w_rsnoopackfirst := true.B
      when (nextMask === Fill(p.beatCount, 1.U(1.W))) {
        stateReg(snpDataId).w_rsnoopacklast := true.B
      }
    }
  }
  assert(!(io.snpResp.valid && snpRespInRange && !validReg(snpRespId)),
    "upstream Snoop response targets an unallocated MSHR")
  assert(!(io.snpDataResp.valid && snpDataInRange && !validReg(snpDataId)),
    "upstream Snoop data targets an unallocated MSHR")

  val replId = io.replResp.bits.mshrId
  when (io.replResp.valid && !io.replResp.bits.retry && validReg(replId)) {
    dirReg(replId).way := io.replResp.bits.way
    dirReg(replId).tag := io.replResp.bits.tag
    dirReg(replId).meta := io.replResp.bits.meta
    stateReg(replId).w_replResp := true.B
    when (io.replResp.bits.meta.state =/= CacheState.I && !victimReleasedReg(replId)) {
      victimPendingReg(replId) := true.B
      replayDoneReg(replId) := false.B
      stateReg(replId).s_release := false.B
      // A dirty victim waits for CompDBIDResp, a clean one for the Evict Comp.
      stateReg(replId).w_releaseack := false.B
      when (io.replResp.bits.meta.state === CacheState.UD) {
        stateReg(replId).s_cbwrdata := false.B
      }
    }
  }

  when (io.victimDataReady.valid) {
    victimDataReadyReg(io.victimDataReady.bits) := true.B
  }
  when (io.victimReleaseDone.valid) {
    victimReleasedReg(io.victimReleaseDone.bits) := true.B
    victimPendingReg(io.victimReleaseDone.bits) := false.B
    when (!InternalOpcode.isCmo(taskReg(io.victimReleaseDone.bits).opcode)) {
      stateReg(io.victimReleaseDone.bits).s_refill := false.B
      replayDoneReg(io.victimReleaseDone.bits) := false.B
    }
  }

  val victimCandidates = VecInit((0 until p.mshrCount).map(i =>
    validReg(i) && victimPendingReg(i) && !stateReg(i).s_release &&
      (dirReg(i).meta.state === CacheState.SC || dirReg(i).meta.state === CacheState.UC ||
        dirReg(i).meta.state === CacheState.UD && victimDataReadyReg(i)) &&
      stateReg(i).s_rcompack))
  val victimValid = victimCandidates.asUInt.orR
  val victimId = PriorityEncoder(victimCandidates)
  val txReqCandidates = VecInit((0 until p.mshrCount).map(i => {
    val cmoDirtyBlocked = InternalOpcode.isCmo(taskReg(i).opcode) &&
      taskReg(i).opcode =/= InternalOpcode.MakeInvalid &&
      dirReg(i).meta.state === CacheState.UD && !victimReleasedReg(i)
    // MSHR doc 4.2: the downstream CMO request waits for the nested
    // reverse Snoop to be acknowledged.
    val cmoSnoopBlocked = InternalOpcode.isCmo(taskReg(i).opcode) &&
      !stateReg(i).w_rsnoopacklast
    val needsPermission = (taskReg(i).opcode === InternalOpcode.ReadUnique ||
      taskReg(i).opcode === InternalOpcode.MakeUnique) &&
      dirReg(i).meta.state === CacheState.SC
    validReg(i) && taskReg(i).channel =/= TaskChannel.Snp && !cmoDirtyBlocked &&
      !cmoSnoopBlocked && !stateReg(i).s_acquire && (!dirReg(i).hit || needsPermission ||
        InternalOpcode.isCmo(taskReg(i).opcode))
  }))
  val txReqValid = txReqCandidates.asUInt.orR
  val acquireId = PriorityEncoder(txReqCandidates)
  val victimDirty = victimValid && dirReg(victimId).meta.state === CacheState.UD
  val txReqId = Mux(victimValid, victimId, acquireId)
  val txReqTask = Wire(new TaskBundle(p))
  txReqTask := taskReg(txReqId)
  txReqTask.mshrTask := true.B
  txReqTask.mshrId := txReqId
  when (victimValid) {
    txReqTask.tag := dirReg(victimId).tag
    txReqTask.way := dirReg(victimId).way
    txReqTask.expCompData := false.B
    txReqTask.allowRetry := true.B
    txReqTask.pCrdType := 0.U
    txReqTask.chiOpcode := Mux(victimDirty,
      DownstreamOpcode.WriteBackFull, DownstreamOpcode.Evict)
  }.otherwise {
    val isCmoTx = InternalOpcode.isCmo(taskReg(acquireId).opcode)
    txReqTask.expCompData := !isCmoTx
    txReqTask.allowRetry := !reissueArmedReg(acquireId)
    txReqTask.pCrdType := Mux(reissueArmedReg(acquireId), retryPCrdReg(acquireId), 0.U)
    txReqTask.chiOpcode := MuxLookup(taskReg(acquireId).opcode,
      DownstreamOpcode.ReadNotSharedDirty)(Seq(
        InternalOpcode.ReadUnique -> DownstreamOpcode.ReadUnique,
      InternalOpcode.StashUnique -> DownstreamOpcode.ReadUnique,
        InternalOpcode.MakeUnique -> DownstreamOpcode.MakeUnique,
        InternalOpcode.CleanShared -> DownstreamOpcode.CleanShared,
        InternalOpcode.CleanInvalid -> DownstreamOpcode.CleanInvalid,
        InternalOpcode.MakeInvalid -> DownstreamOpcode.MakeInvalid))
  }
  io.chiTXREQTask.valid := victimValid || txReqValid
  io.chiTXREQTask.bits := txReqTask
  when (io.chiTXREQTask.fire) {
    when (victimValid) {
      stateReg(victimId).s_release := true.B
      when (!victimDirty) {
        victimPendingReg(victimId) := false.B
        victimReleasedReg(victimId) := true.B
        stateReg(victimId).s_refill := false.B
      }
    }.otherwise {
      stateReg(acquireId).s_acquire := true.B
      stateReg(acquireId).s_reissue := true.B
      reissueArmedReg(acquireId) := false.B
    }
  }

  val releaseCandidates = VecInit((0 until p.mshrCount).map(i =>
    validReg(i) && stateReg(i).w_releaseack && !stateReg(i).s_cbwrdata))
  val releaseValid = releaseCandidates.asUInt.orR
  val releaseId = PriorityEncoder(releaseCandidates)
  val releaseTask = Wire(new TaskBundle(p))
  releaseTask := taskReg(releaseId)
  releaseTask.mshrTask := true.B
  releaseTask.mshrId := releaseId
  releaseTask.way := dirReg(releaseId).way
  releaseTask.refill := false.B
  releaseTask.replaceData := true.B
  releaseTask.releaseVictim := true.B
  releaseTask.chiOpcode := DownstreamDataOpcode.CopyBackWrData
  releaseTask.tgtID := victimTgtReg(releaseId)
  releaseTask.txnID := victimTxnReg(releaseId)
  releaseTask.dbID := 0.U
  releaseTask.resp := 6.U
  releaseTask.txTarget := (1 << TxTarget.ChiDat).U

  val replayTask = Wire(new TaskBundle(p))
  // Replay gating per MSHR doc 4.2: mp_resp waits for the downstream data and
  // the replace-Snoop acknowledgement together (false-as-valid preset bits
  // pass entries that need neither); mp_snpresp waits for the probe ack.
  val replayCandidates = VecInit((0 until p.mshrCount).map(i => {
    val isSnp = taskReg(i).channel === TaskChannel.Snp
    val isCmo = InternalOpcode.isCmo(taskReg(i).opcode)
    val replayPending = Mux(isSnp, !stateReg(i).s_snpresp,
      Mux(isCmo, !stateReg(i).s_cmoresp, !stateReg(i).s_refill))
    val responseReady = Mux(isSnp, stateReg(i).w_psnoopacklast,
      // CPL2 pending_grant_valid: grantlast, grant and the replace-Snoop
      // acknowledgement together (CompData states the grant at the first
      // beat, so grantlast is what protects the data).
      stateReg(i).w_grantlast && stateReg(i).w_grant && stateReg(i).w_rsnoopacklast)
    validReg(i) && replayPending && responseReady
  }))
  val replayValid = replayCandidates.asUInt.orR
  val replayId = PriorityEncoder(replayCandidates)
  replayTask := taskReg(replayId)
  replayTask.mshrTask := true.B
  replayTask.mshrId := replayId
  replayTask.way := dirReg(replayId).way
  replayTask.refill := stateReg(replayId).w_grant && !dirReg(replayId).hit &&
    taskReg(replayId).opcode =/= InternalOpcode.MakeUnique &&
    !InternalOpcode.isCmo(taskReg(replayId).opcode)
  replayTask.replaceData := snoopDataMaskReg(replayId) === Fill(p.beatCount, 1.U(1.W))
  replayTask.victimReleased := victimReleasedReg(replayId)
  replayTask.denied := deniedReg(replayId)
  replayTask.corrupt := corruptReg(replayId)
  replayTask.wayMask := Fill(p.ways, 1.U(1.W))
  io.mshrTask.valid := releaseValid || replayValid
  io.mshrTask.bits := Mux(releaseValid, releaseTask, replayTask)
  when (io.mshrTask.fire) {
    when (releaseValid) {
      stateReg(releaseId).s_cbwrdata := true.B
    }.otherwise {
      when (taskReg(replayId).channel === TaskChannel.Snp) {
        stateReg(replayId).s_snpresp := true.B
        when (replayTask.chiOpcode === DownstreamSnoopOpcode.SnpSharedFwd ||
          replayTask.chiOpcode === DownstreamSnoopOpcode.SnpCleanFwd ||
          replayTask.chiOpcode === DownstreamSnoopOpcode.SnpOnceFwd ||
          replayTask.chiOpcode === DownstreamSnoopOpcode.SnpNotSharedDirtyFwd ||
          replayTask.chiOpcode === DownstreamSnoopOpcode.SnpPreferUniqueFwd ||
          replayTask.chiOpcode === DownstreamSnoopOpcode.SnpUniqueFwd) {
          stateReg(replayId).s_dct := true.B
        }
      }.elsewhen (InternalOpcode.isCmo(taskReg(replayId).opcode)) {
        stateReg(replayId).s_cmoresp := true.B
        stateReg(replayId).s_cmometaw := true.B
      }.otherwise {
        stateReg(replayId).s_refill := true.B
      }
    }
  }

  for (i <- 0 until p.mshrCount) {
    io.msInfo(i).valid := validReg(i)
    io.msInfo(i).bits.valid := validReg(i)
    io.msInfo(i).bits.set := taskReg(i).set
    io.msInfo(i).bits.way := dirReg(i).way
    io.msInfo(i).bits.tag := taskReg(i).tag
    io.msInfo(i).bits.metaTag := dirReg(i).tag
    io.msInfo(i).bits.meta := dirReg(i).meta
    io.msInfo(i).bits.dirHit := dirReg(i).hit
    io.msInfo(i).bits.blockRefill := !dirReg(i).hit && stateReg(i).w_replResp
    io.msInfo(i).bits.willFree := releaseNow(i)
    io.msInfo(i).bits.aliasTask := aliasMismatchReg(i)
    io.msInfo(i).bits.isPrefetch := taskReg(i).fromL2pft
    io.msInfo(i).bits.mergeA := mergeReg(i)
    io.msInfo(i).bits.wGrantFirst := stateReg(i).w_grantfirst
    io.msInfo(i).bits.wReleaseAck := stateReg(i).w_releaseack
    io.msInfo(i).bits.wReplResp := stateReg(i).w_replResp
    io.msInfo(i).bits.wRsnoopAckLast := Mux(taskReg(i).channel === TaskChannel.Snp,
      stateReg(i).w_psnoopacklast, stateReg(i).w_rsnoopacklast)
    io.msInfo(i).bits.sRelease := stateReg(i).s_release
    io.msInfo(i).bits.sCmoResp := stateReg(i).s_cmoresp
    io.msInfo(i).bits.sCmoMetaW := stateReg(i).s_cmometaw
    io.msInfo(i).bits.replaceData := victimPendingReg(i) && victimDataReadyReg(i)
    io.msInfo(i).bits.releaseToClean := taskReg(i).opcode === InternalOpcode.CleanShared
  }

  val validCount = PopCount(validReg)
  io.count := validCount
  io.block := 0.U.asTypeOf(new BlockInfo)
  io.block.blockREQ := validCount >= (p.mshrCount - 1).U
  io.block.blockSNP := validCount >= p.mshrCount.U
  io.block.blockMSHR := false.B
  assert(!(io.mshrAlloc_s3.valid && !hasAvailable), "MSHR allocation without capacity")
}

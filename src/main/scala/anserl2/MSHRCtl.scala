package anserl2

import chisel3._
import chisel3.util._

/** MSHR allocation table and the address/way information broadcast to ingress logic. */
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
  val reqSentReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val replaySentReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val dataMaskReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(p.beatCount.W))))
  val dataReadyReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val snoopSentReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val snoopDoneReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val snoopDataMaskReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(p.beatCount.W))))
  val replayDoneReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val compAckNeededReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val compAckSentReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val compAckTgtReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.nodeIdBits.W))))
  val compAckTxnReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.dbidBits.W))))
  val reissueReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val retryPendingReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val retrySrcReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.nodeIdBits.W))))
  val retryPCrdReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(4.W))))
  val victimPendingReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimReleasedReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimDataReadyReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimReqSentReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimDBIDReadyReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimDataSentReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val victimTgtReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.nodeIdBits.W))))
  val victimTxnReg = RegInit(VecInit(Seq.fill(p.mshrCount)(0.U(d.dbidBits.W))))
  val cmoRespDoneReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val replDoneReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val mergeReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val deniedReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))
  val corruptReg = RegInit(VecInit(Seq.fill(p.mshrCount)(false.B)))

  val releaseNow = Wire(Vec(p.mshrCount, Bool()))
  for (i <- 0 until p.mshrCount) {
    releaseNow(i) := validReg(i) && (replayDoneReg(i) || io.free(i)) &&
      (!compAckNeededReg(i) || compAckSentReg(i))
  }
  val available = VecInit((0 until p.mshrCount).map(i => !validReg(i) || releaseNow(i)))
  val hasAvailable = available.asUInt.orR
  val allocPtr = PriorityEncoder(available)
  io.mshrAllocPtr := allocPtr

  when (io.mshrAlloc_s3.valid && hasAvailable) {
    validReg(allocPtr) := true.B
    taskReg(allocPtr) := io.mshrAlloc_s3.bits.task
    dirReg(allocPtr) := io.mshrAlloc_s3.bits.dirResult
    reqSentReg(allocPtr) := false.B
    replaySentReg(allocPtr) := false.B
    dataMaskReg(allocPtr) := 0.U
    dataReadyReg(allocPtr) := false.B
    snoopSentReg(allocPtr) := false.B
    snoopDoneReg(allocPtr) := false.B
    snoopDataMaskReg(allocPtr) := 0.U
    replayDoneReg(allocPtr) := false.B
    compAckNeededReg(allocPtr) := false.B
    compAckSentReg(allocPtr) := false.B
    reissueReg(allocPtr) := false.B
    retryPendingReg(allocPtr) := false.B
    victimPendingReg(allocPtr) := false.B
    victimReleasedReg(allocPtr) := false.B
    victimDataReadyReg(allocPtr) := false.B
    victimReqSentReg(allocPtr) := false.B
    victimDBIDReadyReg(allocPtr) := false.B
    victimDataSentReg(allocPtr) := false.B
    cmoRespDoneReg(allocPtr) := false.B
    replDoneReg(allocPtr) := false.B
    mergeReg(allocPtr) := false.B
    deniedReg(allocPtr) := false.B
    corruptReg(allocPtr) := false.B
    when (InternalOpcode.isCmo(io.mshrAlloc_s3.bits.task.opcode) &&
      io.mshrAlloc_s3.bits.task.opcode =/= InternalOpcode.MakeInvalid &&
      io.mshrAlloc_s3.bits.dirResult.meta.state === CacheState.UD) {
      victimPendingReg(allocPtr) := true.B
    }
  }
  for (i <- 0 until p.mshrCount) {
    when (io.free(i)) {
      replayDoneReg(i) := true.B
    }
    when (releaseNow(i) && !(io.mshrAlloc_s3.valid && hasAvailable && allocPtr === i.U)) {
      validReg(i) := false.B
      reqSentReg(i) := false.B
      replaySentReg(i) := false.B
      dataMaskReg(i) := 0.U
      dataReadyReg(i) := false.B
      snoopSentReg(i) := false.B
      snoopDoneReg(i) := false.B
      snoopDataMaskReg(i) := 0.U
      replayDoneReg(i) := false.B
      compAckNeededReg(i) := false.B
      compAckSentReg(i) := false.B
      reissueReg(i) := false.B
      retryPendingReg(i) := false.B
      victimPendingReg(i) := false.B
      victimReleasedReg(i) := false.B
      victimDataReadyReg(i) := false.B
      victimReqSentReg(i) := false.B
      victimDBIDReadyReg(i) := false.B
      victimDataSentReg(i) := false.B
      cmoRespDoneReg(i) := false.B
      replDoneReg(i) := false.B
      mergeReg(i) := false.B
      deniedReg(i) := false.B
      corruptReg(i) := false.B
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
    compAckNeededReg(rxId) := true.B
    compAckTgtReg(rxId) := io.chiRXDAT.bits.homeNID
    compAckTxnReg(rxId) := io.chiRXDAT.bits.dbID
    when (nextMask === Fill(p.beatCount, 1.U(1.W))) {
      dataReadyReg(rxId) := true.B
    }
  }

  val rxRspInRange = io.chiRXRSP.bits.txnID < p.mshrCount.U
  val rxRspId = io.chiRXRSP.bits.txnID(p.mshrBits - 1, 0)
  when (io.chiRXRSP.valid && rxRspInRange && validReg(rxRspId)) {
    deniedReg(rxRspId) := deniedReg(rxRspId) ||
      io.chiRXRSP.bits.respErr === CompactChiRespErr.NDERR
    corruptReg(rxRspId) := corruptReg(rxRspId) ||
      io.chiRXRSP.bits.respErr === CompactChiRespErr.DERR
  }
  when (io.chiRXRSP.valid && rxRspInRange && validReg(rxRspId) &&
    io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.Comp) {
    when (InternalOpcode.isCmo(taskReg(rxRspId).opcode)) {
      cmoRespDoneReg(rxRspId) := true.B
    }.otherwise {
      compAckNeededReg(rxRspId) := true.B
      compAckTgtReg(rxRspId) := io.chiRXRSP.bits.srcID
      compAckTxnReg(rxRspId) := io.chiRXRSP.bits.dbID
      dataReadyReg(rxRspId) := true.B
    }
  }
  when (io.chiRXRSP.valid && rxRspInRange && validReg(rxRspId) &&
    io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.CompDBIDResp &&
    victimReqSentReg(rxRspId)) {
    victimDBIDReadyReg(rxRspId) := true.B
    victimTgtReg(rxRspId) := io.chiRXRSP.bits.srcID
    victimTxnReg(rxRspId) := io.chiRXRSP.bits.dbID
  }
  when (io.chiRXRSP.valid && rxRspInRange && validReg(rxRspId) &&
    io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.RetryAck) {
    retryPendingReg(rxRspId) := true.B
    retrySrcReg(rxRspId) := io.chiRXRSP.bits.srcID
    retryPCrdReg(rxRspId) := io.chiRXRSP.bits.pCrdType
  }
  when (io.chiRXRSP.valid && io.chiRXRSP.bits.opcode === DownstreamResponseOpcode.PCrdGrant) {
    for (i <- 0 until p.mshrCount) {
      when (validReg(i) && retryPendingReg(i) &&
        retrySrcReg(i) === io.chiRXRSP.bits.srcID &&
        retryPCrdReg(i) === io.chiRXRSP.bits.pCrdType) {
        retryPendingReg(i) := false.B
        reissueReg(i) := true.B
        reqSentReg(i) := false.B
      }
    }
  }

  val compAckCandidates = VecInit((0 until p.mshrCount).map(i =>
    validReg(i) && compAckNeededReg(i) && dataReadyReg(i) && !compAckSentReg(i)))
  val compAckValid = compAckCandidates.asUInt.orR
  val compAckId = PriorityEncoder(compAckCandidates)
  io.chiTXRSP.valid := compAckValid
  io.chiTXRSP.bits.txnID := compAckTxnReg(compAckId)
  io.chiTXRSP.bits.srcID := 0.U
  io.chiTXRSP.bits.tgtID := compAckTgtReg(compAckId)
  io.chiTXRSP.bits.opcode := DownstreamResponseOpcode.CompAck
  io.chiTXRSP.bits.dbID := 0.U
  io.chiTXRSP.bits.respErr := 0.U
  io.chiTXRSP.bits.resp := 0.U
  io.chiTXRSP.bits.fwdState := 0.U
  io.chiTXRSP.bits.pCrdType := 0.U
  io.chiTXRSP.bits.traceTag := false.B
  when (io.chiTXRSP.fire) {
    compAckSentReg(compAckId) := true.B
  }

  val snoopCandidates = VecInit((0 until p.mshrCount).map(i => {
    val reqProbe = taskReg(i).channel === TaskChannel.Req &&
      (InternalOpcode.isRead(taskReg(i).opcode) ||
        taskReg(i).opcode === InternalOpcode.MakeUnique)
    validReg(i) && dirReg(i).meta.client && !snoopSentReg(i) &&
      (taskReg(i).channel === TaskChannel.Snp || reqProbe)
  }))
  val snoopValid = snoopCandidates.asUInt.orR
  val snoopId = PriorityEncoder(snoopCandidates)
  val invalidatingSnoop = taskReg(snoopId).channel === TaskChannel.Req &&
    (taskReg(snoopId).opcode === InternalOpcode.ReadUnique ||
      taskReg(snoopId).opcode === InternalOpcode.MakeUnique) ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpUnique ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpUniqueFwd ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpCleanInvalid ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpMakeInvalid ||
    taskReg(snoopId).chiOpcode === DownstreamSnoopOpcode.SnpMakeInvalidStash
  val snoopBlockedByResp = io.upRespInfo.map(info => info.valid &&
    info.bits.set === taskReg(snoopId).set && info.bits.tag === taskReg(snoopId).tag)
    .reduce(_ || _)
  io.cchiSnoopTask.valid := snoopValid && !snoopBlockedByResp
  io.cchiSnoopTask.bits.address := Cat(taskReg(snoopId).tag, taskReg(snoopId).set,
    0.U(p.lineOffsetBits.W))
  io.cchiSnoopTask.bits.chiOpcode := Mux(invalidatingSnoop,
    CompactChiOpcode.Snp.SnpToInvalid, CompactChiOpcode.Snp.SnpToShared)
  io.cchiSnoopTask.bits.targetID := 0.U
  io.cchiSnoopTask.bits.snoopTxnID := snoopId
  when (io.cchiSnoopTask.fire) {
    snoopSentReg(snoopId) := true.B
  }

  val snpRespInRange = io.snpResp.bits.txnID < p.mshrCount.U
  val snpRespId = io.snpResp.bits.txnID(p.mshrBits - 1, 0)
  when (io.snpResp.valid && snpRespInRange && validReg(snpRespId)) {
    snoopDoneReg(snpRespId) := true.B
  }
  val snpDataInRange = io.snpDataResp.bits.txnID < p.mshrCount.U
  val snpDataId = io.snpDataResp.bits.txnID(p.mshrBits - 1, 0)
  val snpDataBeatValid = io.snpDataResp.bits.dataID < p.beatCount.U
  val snpDataBeatMask = UIntToOH(io.snpDataResp.bits.dataID, p.beatCount)
  when (io.snpDataResp.valid && snpDataInRange && snpDataBeatValid && validReg(snpDataId)) {
    val nextMask = snoopDataMaskReg(snpDataId) | snpDataBeatMask
    snoopDataMaskReg(snpDataId) := nextMask
    when (nextMask === Fill(p.beatCount, 1.U(1.W))) {
      snoopDoneReg(snpDataId) := true.B
    }
  }

  val replId = io.replResp.bits.mshrId
  when (io.replResp.valid && !io.replResp.bits.retry && validReg(replId)) {
    dirReg(replId).way := io.replResp.bits.way
    dirReg(replId).tag := io.replResp.bits.tag
    dirReg(replId).meta := io.replResp.bits.meta
    replDoneReg(replId) := true.B
    when (io.replResp.bits.meta.state =/= CacheState.I && !victimReleasedReg(replId)) {
      victimPendingReg(replId) := true.B
    }
  }

  when (io.victimDataReady.valid) {
    victimDataReadyReg(io.victimDataReady.bits) := true.B
  }
  when (io.victimReleaseDone.valid) {
    victimReleasedReg(io.victimReleaseDone.bits) := true.B
    victimPendingReg(io.victimReleaseDone.bits) := false.B
    victimDBIDReadyReg(io.victimReleaseDone.bits) := false.B
    replaySentReg(io.victimReleaseDone.bits) := false.B
  }

  val victimCandidates = VecInit((0 until p.mshrCount).map(i =>
    validReg(i) && victimPendingReg(i) && !victimReqSentReg(i) &&
      (dirReg(i).meta.state === CacheState.SC || dirReg(i).meta.state === CacheState.UC ||
        dirReg(i).meta.state === CacheState.UD && victimDataReadyReg(i)) &&
      (!compAckNeededReg(i) || compAckSentReg(i))))
  val victimValid = victimCandidates.asUInt.orR
  val victimId = PriorityEncoder(victimCandidates)
  val txReqCandidates = VecInit((0 until p.mshrCount).map(i => {
    val cmoDirtyBlocked = InternalOpcode.isCmo(taskReg(i).opcode) &&
      taskReg(i).opcode =/= InternalOpcode.MakeInvalid &&
      dirReg(i).meta.state === CacheState.UD && !victimReleasedReg(i)
    val needsPermission = (taskReg(i).opcode === InternalOpcode.ReadUnique ||
      taskReg(i).opcode === InternalOpcode.MakeUnique) &&
      dirReg(i).meta.state === CacheState.SC
    validReg(i) && taskReg(i).channel =/= TaskChannel.Snp && !cmoDirtyBlocked &&
      !reqSentReg(i) && (!dirReg(i).hit || needsPermission ||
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
    txReqTask.allowRetry := !reissueReg(acquireId)
    txReqTask.pCrdType := Mux(reissueReg(acquireId), retryPCrdReg(acquireId), 0.U)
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
      victimReqSentReg(victimId) := true.B
      when (!victimDirty) {
        victimPendingReg(victimId) := false.B
        victimReleasedReg(victimId) := true.B
        replaySentReg(victimId) := false.B
      }
    }.otherwise {
      reqSentReg(acquireId) := true.B
      reissueReg(acquireId) := false.B
    }
  }

  val releaseCandidates = VecInit((0 until p.mshrCount).map(i =>
    validReg(i) && victimDBIDReadyReg(i) && !victimDataSentReg(i)))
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

  val replayCandidates = VecInit((0 until p.mshrCount).map(i =>
    validReg(i) && !replaySentReg(i) &&
      (dataReadyReg(i) || snoopDoneReg(i) ||
        InternalOpcode.isCmo(taskReg(i).opcode) && cmoRespDoneReg(i))))
  val replayValid = replayCandidates.asUInt.orR
  val replayId = PriorityEncoder(replayCandidates)
  val replayTask = Wire(new TaskBundle(p))
  replayTask := taskReg(replayId)
  replayTask.mshrTask := true.B
  replayTask.mshrId := replayId
  replayTask.way := dirReg(replayId).way
  replayTask.refill := dataReadyReg(replayId) && !dirReg(replayId).hit &&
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
      victimDataSentReg(releaseId) := true.B
    }.otherwise {
      replaySentReg(replayId) := true.B
    }
  }

  for (i <- 0 until p.mshrCount) {
    io.msInfo(i).valid := validReg(i)
    io.msInfo(i).bits.valid := validReg(i)
    io.msInfo(i).bits.set := taskReg(i).set
    io.msInfo(i).bits.way := dirReg(i).way
    io.msInfo(i).bits.tag := taskReg(i).tag
    io.msInfo(i).bits.meta := dirReg(i).meta
    io.msInfo(i).bits.dirHit := dirReg(i).hit
    io.msInfo(i).bits.blockRefill := !dirReg(i).hit && replDoneReg(i)
    io.msInfo(i).bits.willFree := io.free(i)
    io.msInfo(i).bits.aliasTask := false.B
    io.msInfo(i).bits.isPrefetch := taskReg(i).fromL2pft
    io.msInfo(i).bits.mergeA := mergeReg(i)
    io.msInfo(i).bits.wGrantFirst := true.B
    io.msInfo(i).bits.wReleaseAck := true.B
    io.msInfo(i).bits.wReplResp := true.B
    io.msInfo(i).bits.wRsnoopAckLast := true.B
    io.msInfo(i).bits.sRelease := true.B
    io.msInfo(i).bits.sCmoResp := true.B
    io.msInfo(i).bits.sCmoMetaW := true.B
    io.msInfo(i).bits.replaceData := false.B
    io.msInfo(i).bits.releaseToClean := false.B
  }

  val validCount = PopCount(validReg)
  io.count := validCount
  io.block := 0.U.asTypeOf(new BlockInfo)
  io.block.blockREQ := validCount >= (p.mshrCount - 1).U
  io.block.blockSNP := validCount >= p.mshrCount.U
  io.block.blockMSHR := false.B
  assert(!(io.mshrAlloc_s3.valid && !hasAvailable), "MSHR allocation without capacity")
}

package anserl2

import chisel3._
import chisel3.util._

/**
  * Initial MainPipe decision stage.
  *
  * This stage owns the s3 decision boundary: it either allocates an MSHR for
  * a directory miss/maintenance request, starts a DataStorage read for a
  * local hit, or emits a local no-data completion. Data-bearing completion,
  * directory writes, and MSHR replay tasks are subsequent stages.
  */
class MainPipe(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val taskFromArb_s2 = Input(Valid(new TaskBundle(p)))
    val dirResp_s3 = Input(Valid(new DirResult(p)))
    val replResp_s3 = Input(Valid(new ReplacerResult(p)))
    val refillBufResp_s3 = Input(Valid(new DSBlock(p)))
    val writeBackBufResp_s3 = Input(Valid(new DSBlock(p)))
    val dsRdata_s5 = Input(new DSBlock(p))
    val dsError_s5 = Input(Bool())
    val mshrAlloc_s3 = Output(Valid(new MSHRRequest(p)))
    val mshrAllocPtr = Input(UInt(p.mshrBits.W))
    val cchiTXRSPTask = Decoupled(new TaskBundle(p))
    val cchiTXDATTask = Decoupled(new TaskWithData(p))
    val chiTXRSPTask = Decoupled(new TaskBundle(p))
    val chiTXDATTask = Decoupled(new TaskWithData(p))
    val chiDCTTask = Decoupled(new TaskWithData(p))
    val metaWReq = Output(Valid(new MetaWrite(p)))
    val tagWReq = Output(Valid(new TagWrite(p)))
    val mshrDone = Output(Valid(UInt(p.mshrBits.W)))
    val writeBackDrainDone = Output(Valid(UInt(p.wbbBits.W)))
    val victimWrite = Output(Valid(new WBBWrite(p)))
    val victimDataReady = Output(Valid(UInt(p.mshrBits.W)))
    val victimReleaseDone = Output(Valid(UInt(p.mshrBits.W)))
    val cmoLineDone = Output(Bool())
    val dsReq_s3 = Output(Valid(new DSRequest(p)))
    val dsWdata_s3 = Output(new DSBlock(p))
  })

  val task = io.taskFromArb_s2.bits
  val dir = io.dirResp_s3.bits
  val isSnoop = task.channel === TaskChannel.Snp
  val isDrain = task.mshrTask && task.drainWriteBack && io.writeBackBufResp_s3.valid
  val isReplay = task.mshrTask && task.refill && io.replResp_s3.valid
  val isMshrCmo = task.mshrTask && InternalOpcode.isCmo(task.opcode) && !task.refill
  val isReqProbeReplay = task.mshrTask && task.channel === TaskChannel.Req &&
    !task.refill && !InternalOpcode.isCmo(task.opcode) && !task.releaseVictim &&
    (InternalOpcode.isRead(task.opcode) || task.opcode === InternalOpcode.MakeUnique)
  val active = io.taskFromArb_s2.valid &&
    (io.dirResp_s3.valid || isReplay || isMshrCmo || isReqProbeReplay || isDrain ||
      task.releaseVictim ||
      (task.mshrTask && isSnoop))
  val isMaintenance = InternalOpcode.isCmo(task.opcode)
  val isMiss = !Mux(isReplay, true.B, dir.hit)
  val flushInvalid = active && task.cmoAll && !dir.hit
  val isEvent = task.opcode === InternalOpcode.Evict ||
    task.opcode === InternalOpcode.WriteBackFull
  val snoopNeedsUpstream = isSnoop && dir.hit && dir.meta.client
  val reqNeedsUpstream = !isSnoop && dir.hit && dir.meta.client &&
    (InternalOpcode.isRead(task.opcode) || task.opcode === InternalOpcode.MakeUnique)
  val reqNeedsPermission = !isSnoop && dir.hit &&
    (task.opcode === InternalOpcode.ReadUnique || task.opcode === InternalOpcode.MakeUnique) &&
    dir.meta.state === CacheState.SC
  val needsMshr = active && !task.mshrTask && !isEvent && !flushInvalid &&
    (snoopNeedsUpstream || reqNeedsUpstream || reqNeedsPermission || !isSnoop &&
      (isMiss || isMaintenance))

  val readTask_q = RegInit(0.U.asTypeOf(new TaskBundle(p)))
  val dsReq_q = RegInit(0.U.asTypeOf(new DSRequest(p)))
  val dsWdata_q = RegInit(0.U.asTypeOf(new DSBlock(p)))
  val readPending1 = RegInit(false.B)
  val readPending2 = RegInit(false.B)
  val victimPending1 = RegInit(false.B)
  val victimPending2 = RegInit(false.B)
  val victimId_q = RegInit(0.U(p.mshrBits.W))
  io.mshrAlloc_s3.valid := needsMshr
  io.mshrAlloc_s3.bits.task := task
  io.mshrAlloc_s3.bits.dirResult := dir

  val cmoComplete = isMshrCmo
  val isStash = InternalOpcode.isStash(task.opcode)
  val stashRefillReady = isReplay && isStash && io.refillBufResp_s3.valid &&
    (io.replResp_s3.bits.meta.state === CacheState.I || task.victimReleased)
  val localStashComplete = active && !needsMshr && !task.mshrTask && isStash
  val permissionComplete = isReqProbeReplay && task.opcode === InternalOpcode.MakeUnique
  val localNoData = active && !needsMshr &&
    (task.opcode === InternalOpcode.Evict ||
      task.opcode === InternalOpcode.WriteBackFull ||
      task.opcode === InternalOpcode.MakeUnique)
  io.cchiTXRSPTask.valid := localNoData || (cmoComplete && !task.cmoAll) ||
    ((localStashComplete || stashRefillReady) && task.expCompStash) || permissionComplete
  io.cchiTXRSPTask.bits := task
  when (task.opcode === InternalOpcode.WriteBackFull) {
    io.cchiTXRSPTask.bits.way := dir.way
  }
  io.cchiTXRSPTask.bits.resp := 0.U
  io.cchiTXRSPTask.bits.denied := false.B
  io.cchiTXRSPTask.bits.corrupt := dir.error

  val snoopResp = Mux(!dir.hit, 0.U,
    Mux(dir.meta.state === CacheState.SC, 1.U,
      Mux(dir.meta.state === CacheState.UC, 2.U, 6.U)))
  val snoopNeedsData = isSnoop && dir.hit &&
    (dir.meta.state === CacheState.UD || task.retToSrc)
  val localSnoopRsp = active && isSnoop && !needsMshr && !snoopNeedsData
  io.chiTXRSPTask.valid := localSnoopRsp
  io.chiTXRSPTask.bits := task
  io.chiTXRSPTask.bits.chiOpcode := DownstreamResponseOpcode.SnpResp
  io.chiTXRSPTask.bits.resp := snoopResp
  io.chiTXRSPTask.bits.tgtID := task.srcID

  val localRead = active && !needsMshr && !task.mshrTask &&
    (InternalOpcode.isRead(task.opcode) || snoopNeedsData)
  val refillDataAvailable = isReplay && io.refillBufResp_s3.valid
  val victimBlocksRefill = refillDataAvailable && !task.denied &&
    io.replResp_s3.bits.meta.state =/= CacheState.I && !task.victimReleased
  val dirtyVictimCapture = victimBlocksRefill &&
    io.replResp_s3.bits.meta.state === CacheState.UD
  val replayDataValid = refillDataAvailable && !victimBlocksRefill
  val installRefill = replayDataValid && !task.denied
  val snoopWbbData = isSnoop && task.mshrTask && task.replaceData &&
    io.writeBackBufResp_s3.valid
  val reqWbbData = isReqProbeReplay && task.replaceData && io.writeBackBufResp_s3.valid
  val probeStorageRead = isReqProbeReplay && !task.replaceData &&
    task.opcode =/= InternalOpcode.MakeUnique
  val victimReleaseData = task.mshrTask && task.releaseVictim &&
    io.writeBackBufResp_s3.valid
  val dirtyCmoCapture = active && !task.mshrTask && needsMshr &&
    (task.opcode === InternalOpcode.CleanShared || task.opcode === InternalOpcode.CleanInvalid) &&
    dir.hit && dir.meta.state === CacheState.UD
  io.dsReq_s3.valid := localRead || snoopWbbData || reqWbbData || probeStorageRead ||
    dirtyVictimCapture || dirtyCmoCapture || isDrain || installRefill
  val dsReqComputed = Wire(new DSRequest(p))
  dsReqComputed.set := task.set
  dsReqComputed.way := Mux(isReplay, io.replResp_s3.bits.way,
    Mux(task.mshrTask, task.way, dir.way))
  val dsWdataComputed = Mux(isDrain || reqWbbData || snoopWbbData, io.writeBackBufResp_s3.bits,
    Mux(isReplay, io.refillBufResp_s3.bits, 0.U.asTypeOf(new DSBlock(p))))
  dsReqComputed.wen := installRefill || isDrain || reqWbbData || snoopWbbData
  when (io.dsReq_s3.valid) {
    dsReq_q := dsReqComputed
    dsWdata_q := dsWdataComputed
  }
  io.dsReq_s3.bits := Mux(io.dsReq_s3.valid, dsReqComputed, dsReq_q)
  io.dsWdata_s3 := Mux(io.dsReq_s3.valid, dsWdataComputed, dsWdata_q)

  when (localRead || probeStorageRead) {
    readTask_q := task
    when (isSnoop) {
      readTask_q.resp := snoopResp
      readTask_q.tgtID := task.srcID
      readTask_q.dbID := task.txnID
    }
  }
  readPending1 := localRead || probeStorageRead
  readPending2 := readPending1
  victimPending1 := dirtyVictimCapture || dirtyCmoCapture
  victimPending2 := victimPending1
  when (dirtyVictimCapture) {
    victimId_q := task.mshrId
  }.elsewhen (dirtyCmoCapture) {
    victimId_q := io.mshrAllocPtr
  }

  val localDataValid = readPending2
  val localReqData = localDataValid && readTask_q.channel === TaskChannel.Req
  val reqWbbDataValid = reqWbbData
  val replayReturnsData = replayDataValid && !InternalOpcode.isStash(task.opcode)
  val localSnoopData = localDataValid && readTask_q.channel === TaskChannel.Snp
  val snoopWbbDataValid = snoopWbbData
  val snoopResponseTask = Mux(snoopWbbDataValid, task, readTask_q)
  val forwardedSnoop = snoopResponseTask.chiOpcode === DownstreamSnoopOpcode.SnpSharedFwd ||
    snoopResponseTask.chiOpcode === DownstreamSnoopOpcode.SnpCleanFwd ||
    snoopResponseTask.chiOpcode === DownstreamSnoopOpcode.SnpOnceFwd ||
    snoopResponseTask.chiOpcode === DownstreamSnoopOpcode.SnpNotSharedDirtyFwd ||
    snoopResponseTask.chiOpcode === DownstreamSnoopOpcode.SnpPreferUniqueFwd ||
    snoopResponseTask.chiOpcode === DownstreamSnoopOpcode.SnpUniqueFwd
  val forwardedData = (localSnoopData || snoopWbbDataValid) && forwardedSnoop
  io.cchiTXDATTask.valid := localReqData || replayReturnsData ||
    (reqWbbDataValid && task.opcode =/= InternalOpcode.MakeUnique)
  io.cchiTXDATTask.bits.task := Mux(replayReturnsData || reqWbbDataValid, task, readTask_q)
  io.cchiTXDATTask.bits.task.corrupt := Mux(replayReturnsData || reqWbbDataValid,
    task.corrupt, readTask_q.corrupt) || io.dsError_s5
  io.cchiTXDATTask.bits.data := Mux(reqWbbDataValid, io.writeBackBufResp_s3.bits,
    Mux(replayDataValid, io.refillBufResp_s3.bits, io.dsRdata_s5))

  io.chiTXDATTask.valid := localSnoopData || snoopWbbDataValid || victimReleaseData
  io.chiTXDATTask.bits.task := Mux(victimReleaseData, task,
    Mux(snoopWbbDataValid, task, readTask_q))
  when (!victimReleaseData) {
    io.chiTXDATTask.bits.task.chiOpcode := Mux(forwardedData,
      DownstreamDataOpcode.SnpRespDataFwded, DownstreamDataOpcode.SnpRespData)
    io.chiTXDATTask.bits.task.resp := snoopResponseTask.resp
    io.chiTXDATTask.bits.task.tgtID := snoopResponseTask.srcID
    io.chiTXDATTask.bits.task.dbID := snoopResponseTask.txnID
  }
  io.chiTXDATTask.bits.task.corrupt := Mux(victimReleaseData || snoopWbbDataValid,
    task.corrupt, readTask_q.corrupt) || io.dsError_s5
  io.chiTXDATTask.bits.data := Mux(victimReleaseData || snoopWbbDataValid,
    io.writeBackBufResp_s3.bits, io.dsRdata_s5)

  io.chiDCTTask.valid := forwardedData
  io.chiDCTTask.bits := io.chiTXDATTask.bits
  io.chiDCTTask.bits.task.chiOpcode := DownstreamDataOpcode.CompData
  io.chiDCTTask.bits.task.tgtID := snoopResponseTask.fwdNID
  io.chiDCTTask.bits.task.txnID := snoopResponseTask.fwdTxnID
  io.chiDCTTask.bits.task.homeNID := snoopResponseTask.srcID
  io.chiDCTTask.bits.task.dbID := snoopResponseTask.txnID

  val snoopInvalidates = task.chiOpcode === DownstreamSnoopOpcode.SnpUnique ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpUniqueFwd ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpCleanInvalid ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpMakeInvalid ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpMakeInvalidStash
  val localReqMetaWrite = active && !needsMshr && !task.mshrTask && dir.hit &&
    (task.opcode === InternalOpcode.ReadShared ||
      task.opcode === InternalOpcode.ReadUnique || task.opcode === InternalOpcode.MakeUnique)
  val reqProbeMetaWrite = isReqProbeReplay
  val snoopMetaWrite = active && isSnoop && dir.hit && !needsMshr
  val cmoMetaWrite = cmoComplete && dir.hit
  val drainMetaWrite = isDrain
  io.metaWReq.valid := installRefill || snoopMetaWrite || cmoMetaWrite ||
    localReqMetaWrite || reqProbeMetaWrite || drainMetaWrite
  io.metaWReq.bits.set := task.set
  io.metaWReq.bits.way := Mux(installRefill, io.replResp_s3.bits.way,
    Mux(isDrain || reqProbeMetaWrite, task.way, dir.way))
  io.metaWReq.bits.meta := Mux(installRefill, io.replResp_s3.bits.meta,
    Mux(reqProbeMetaWrite, 0.U.asTypeOf(new MetaEntry(p)), dir.meta))
  when (installRefill) {
    io.metaWReq.bits.meta.state := Mux(task.opcode === InternalOpcode.ReadUnique ||
      task.opcode === InternalOpcode.StashUnique, CacheState.UC, CacheState.SC)
    io.metaWReq.bits.meta.client := true.B
    io.metaWReq.bits.meta.dataErr := task.corrupt
  }.elsewhen (snoopMetaWrite) {
    io.metaWReq.bits.meta.state := Mux(snoopInvalidates, CacheState.I,
      Mux(dir.meta.state === CacheState.UD, CacheState.SC, dir.meta.state))
    when (task.mshrTask) {
      io.metaWReq.bits.meta.client := false.B
    }
  }.elsewhen (cmoMetaWrite) {
    io.metaWReq.bits.meta.state := CacheState.I
    io.metaWReq.bits.meta.client := false.B
  }.elsewhen (localReqMetaWrite) {
    io.metaWReq.bits.meta.state := Mux(task.opcode === InternalOpcode.ReadShared,
      CacheState.SC, dir.meta.state)
    io.metaWReq.bits.meta.client := true.B
    io.metaWReq.bits.meta.alias := task.alias
    io.metaWReq.bits.meta.accessed := true.B
  }.elsewhen (reqProbeMetaWrite) {
    io.metaWReq.bits.meta.state := Mux(task.opcode === InternalOpcode.ReadUnique ||
      task.opcode === InternalOpcode.MakeUnique, CacheState.UC, CacheState.SC)
    io.metaWReq.bits.meta.client := true.B
    io.metaWReq.bits.meta.alias := task.alias
    io.metaWReq.bits.meta.accessed := true.B
  }.elsewhen (drainMetaWrite) {
    io.metaWReq.bits.meta := 0.U.asTypeOf(new MetaEntry(p))
    io.metaWReq.bits.meta.state := CacheState.UD
    io.metaWReq.bits.meta.client := false.B
  }
  io.tagWReq.valid := installRefill
  io.tagWReq.bits.set := task.set
  io.tagWReq.bits.way := io.replResp_s3.bits.way
  io.tagWReq.bits.tag := task.tag
  val refillDone = replayReturnsData && io.cchiTXDATTask.ready
  val snoopDataAccepted = io.chiTXDATTask.valid && io.chiTXDATTask.ready &&
    (!forwardedData || io.chiDCTTask.ready)
  val snoopDone = task.mshrTask && isSnoop &&
    ((io.chiTXRSPTask.valid && io.chiTXRSPTask.ready) || snoopDataAccepted)
  val cmoDone = cmoComplete && (task.cmoAll || io.cchiTXRSPTask.ready)
  val stashDone = stashRefillReady && (!task.expCompStash || io.cchiTXRSPTask.ready)
  val permissionDone = permissionComplete && io.cchiTXRSPTask.ready
  io.cmoLineDone := flushInvalid || cmoDone
  val reqProbeDone = (reqWbbDataValid && io.cchiTXDATTask.ready) ||
    (localReqData && readTask_q.mshrTask && io.cchiTXDATTask.ready)
  io.mshrDone.valid := refillDone || snoopDone || cmoDone || reqProbeDone ||
    stashDone || permissionDone
  io.mshrDone.bits := task.mshrId
  io.writeBackDrainDone.valid := isDrain
  io.writeBackDrainDone.bits := task.writeBackId
  io.victimWrite.valid := victimPending2
  io.victimWrite.bits.id := victimId_q
  io.victimWrite.bits.beatMask := Fill(p.beatCount, 1.U(1.W))
  io.victimWrite.bits.data := io.dsRdata_s5
  io.victimDataReady.valid := victimPending2
  io.victimDataReady.bits := victimId_q
  io.victimReleaseDone.valid := victimReleaseData && io.chiTXDATTask.ready
  io.victimReleaseDone.bits := task.mshrId

  assert(!(io.replResp_s3.valid && !task.mshrTask),
    "replacement results are only valid for MSHR replay tasks")
}

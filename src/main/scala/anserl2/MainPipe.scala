package anserl2

import chisel3._
import chisel3.util._

/** Transmit context carried across s4/s5 while outputs wait for acceptance. */
class MainPipeStage(p: CacheParams) extends Bundle {
  val task = new TaskBundle(p)
  val data = new DSBlock(p)
  val pendUpRsp = Bool()
  val pendUpDat = Bool()
  val pendDownRsp = Bool()
  val pendDownDat = Bool()
  val datFwd = Bool()
  val datFromDS = Bool()
  val victimCapture = Bool()
  val doneEn = Bool()
}

/**
  * MainPipe s3-s5. s3 owns the decision boundary: MSHR allocation, directory
  * writes, DataStorage access, and transmit task generation. Every transmit
  * output retries from stage registers at s4 and s5 (priority s5 > s4 > s3)
  * until its queue accepts it, so a task never disappears under consumer
  * backpressure. A forwarded Snoop holds its Home data task and DCT task
  * together until both queues can accept them. mshrDone is emitted once per
  * MSHR task when all of its outputs have been accepted; a completion that
  * loses the single mshrDone port advances as an empty shell and pulses at
  * the next stage (s5 always wins the port, so pulses never drop).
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
    val statusVecToTX = Output(Vec(3, Valid(new PipeStatusWithCCHI(p))))
  })

  // ---------------- s3 decision ----------------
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

  io.mshrAlloc_s3.valid := needsMshr
  io.mshrAlloc_s3.bits.task := task
  io.mshrAlloc_s3.bits.dirResult := dir

  val cmoComplete = isMshrCmo
  val isStash = InternalOpcode.isStash(task.opcode)
  val stashRefillReady = isReplay && isStash && io.refillBufResp_s3.valid &&
    (io.replResp_s3.bits.meta.state === CacheState.I || task.victimReleased)
  val localStashComplete = active && !needsMshr && !task.mshrTask && isStash
  val permissionComplete = isReqProbeReplay && task.opcode === InternalOpcode.MakeUnique
  val localNoData = active && !needsMshr && !task.mshrTask &&
    (task.opcode === InternalOpcode.Evict ||
      task.opcode === InternalOpcode.WriteBackFull ||
      task.opcode === InternalOpcode.MakeUnique)

  // Downstream Snoop response construction from the documented table: the
  // data-back responses encode the data's dirtiness, no-data responses
  // encode the post-snoop local state (I when the snoop removes the copy).
  val snoopState = Mux(dir.hit, dir.meta.state, CacheState.I)
  val snoopInvalidatesNow = DownstreamSnoopTable.invalidates(task.chiOpcode, snoopState)
  val snoopNeedsData = isSnoop &&
    DownstreamSnoopTable.dataReturned(task.chiOpcode, dir.hit, snoopState, task.retToSrc)
  val snoopResp = Mux(snoopNeedsData,
    Mux(snoopState === CacheState.UD, DownstreamSnoopTable.RespDirty,
      DownstreamSnoopTable.respEncoding(snoopState)),
    DownstreamSnoopTable.respEncoding(
      Mux(snoopInvalidatesNow, CacheState.I, snoopState)))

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

  // ---------------- s3 transmit wants ----------------
  val fwdSnoopOpcode = task.chiOpcode === DownstreamSnoopOpcode.SnpSharedFwd ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpCleanFwd ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpOnceFwd ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpNotSharedDirtyFwd ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpPreferUniqueFwd ||
    task.chiOpcode === DownstreamSnoopOpcode.SnpUniqueFwd

  val s3UpRspWant = localNoData || (cmoComplete && !task.cmoAll) ||
    ((localStashComplete || stashRefillReady) && task.expCompStash) || permissionComplete
  val s3UpDatWant = (replayDataValid && !isStash) ||
    (reqWbbData && task.opcode =/= InternalOpcode.MakeUnique)
  val s3DeferUpDat = (active && !needsMshr && !task.mshrTask &&
    InternalOpcode.isRead(task.opcode)) || probeStorageRead
  val s3DeferDownDat = active && !needsMshr && !task.mshrTask && isSnoop && snoopNeedsData
  val s3DownRspWant = active && isSnoop && !needsMshr && !snoopNeedsData
  val s3DownDatWant = snoopWbbData || victimReleaseData

  // s3 copy of the task with every transmit field resolved.
  val s3TxTask = Wire(new TaskBundle(p))
  s3TxTask := task
  when (s3UpRspWant) {
    when (task.opcode === InternalOpcode.WriteBackFull) {
      s3TxTask.way := dir.way
    }
    s3TxTask.resp := 0.U
    s3TxTask.denied := false.B
    s3TxTask.corrupt := dir.error
  }
  when (s3DownRspWant) {
    s3TxTask.chiOpcode := DownstreamResponseOpcode.SnpResp
    s3TxTask.resp := snoopResp
    s3TxTask.fwdState := DownstreamSnoopTable.fwdState(task.chiOpcode)
    s3TxTask.tgtID := task.srcID
  }
  when (!victimReleaseData && (snoopWbbData || s3DeferDownDat)) {
    s3TxTask.chiOpcode := Mux(fwdSnoopOpcode,
      DownstreamDataOpcode.SnpRespDataFwded, DownstreamDataOpcode.SnpRespData)
    s3TxTask.resp := Mux(snoopWbbData, task.resp, snoopResp)
    s3TxTask.fwdState := DownstreamSnoopTable.fwdState(task.chiOpcode)
    s3TxTask.tgtID := task.srcID
    s3TxTask.dbID := task.txnID
  }
  when (dirtyCmoCapture) {
    s3TxTask.mshrId := io.mshrAllocPtr
  }

  val s3CapData = Mux(s3UpDatWant,
    Mux(reqWbbData, io.writeBackBufResp_s3.bits, io.refillBufResp_s3.bits),
    Mux(s3DownDatWant, io.writeBackBufResp_s3.bits, 0.U.asTypeOf(new DSBlock(p))))
  val s3DoneEn = task.mshrTask && !task.drainWriteBack && !task.releaseVictim &&
    !victimBlocksRefill

  // ---------------- stage registers ----------------
  val s4 = RegInit(0.U.asTypeOf(new MainPipeStage(p)))
  val s4_valid = RegInit(false.B)
  val s5 = RegInit(0.U.asTypeOf(new MainPipeStage(p)))
  val s5_valid = RegInit(false.B)

  // ---------------- per-target outputs, priority s5 > s4 > s3 ----------------
  val upRspFrom5 = s5_valid && s5.pendUpRsp
  val upRspFrom4 = s4_valid && s4.pendUpRsp && !upRspFrom5
  val upRspFrom3 = active && s3UpRspWant && !upRspFrom5 && !upRspFrom4
  io.cchiTXRSPTask.valid := upRspFrom5 || upRspFrom4 || upRspFrom3
  io.cchiTXRSPTask.bits := Mux(upRspFrom5, s5.task, Mux(upRspFrom4, s4.task, s3TxTask))
  val upRspFire3 = upRspFrom3 && io.cchiTXRSPTask.ready
  val upRspFire4 = upRspFrom4 && io.cchiTXRSPTask.ready
  val upRspFire5 = upRspFrom5 && io.cchiTXRSPTask.ready

  val upDatFrom5 = s5_valid && s5.pendUpDat
  val upDatFrom4 = s4_valid && s4.pendUpDat && !upDatFrom5 && !s4.datFromDS
  val upDatFrom3 = active && s3UpDatWant && !upDatFrom5 && !upDatFrom4
  io.cchiTXDATTask.valid := upDatFrom5 || upDatFrom4 || upDatFrom3
  val upDatSel = Mux(upDatFrom5, s5.task, Mux(upDatFrom4, s4.task, s3TxTask))
  io.cchiTXDATTask.bits.task := upDatSel
  io.cchiTXDATTask.bits.task.corrupt := upDatSel.corrupt || io.dsError_s5
  io.cchiTXDATTask.bits.data := Mux(upDatFrom5, Mux(s5.datFromDS, io.dsRdata_s5, s5.data),
    Mux(upDatFrom4, s4.data, s3CapData))
  val upDatFire3 = upDatFrom3 && io.cchiTXDATTask.ready
  val upDatFire4 = upDatFrom4 && io.cchiTXDATTask.ready
  val upDatFire5 = upDatFrom5 && io.cchiTXDATTask.ready

  val downRspFrom5 = s5_valid && s5.pendDownRsp
  val downRspFrom4 = s4_valid && s4.pendDownRsp && !downRspFrom5
  val downRspFrom3 = active && s3DownRspWant && !downRspFrom5 && !downRspFrom4
  io.chiTXRSPTask.valid := downRspFrom5 || downRspFrom4 || downRspFrom3
  io.chiTXRSPTask.bits := Mux(downRspFrom5, s5.task, Mux(downRspFrom4, s4.task, s3TxTask))
  val downRspFire3 = downRspFrom3 && io.chiTXRSPTask.ready
  val downRspFire4 = downRspFrom4 && io.chiTXRSPTask.ready
  val downRspFire5 = downRspFrom5 && io.chiTXRSPTask.ready

  // The forwarded-Snoop Home task and DCT task are one unit: both fire in the
  // same cycle or neither does.
  val downDatFrom5 = s5_valid && s5.pendDownDat
  val downDatFrom4 = s4_valid && s4.pendDownDat && !downDatFrom5 && !s4.datFromDS
  val downDatFrom3 = active && s3DownDatWant && !downDatFrom5 && !downDatFrom4
  val pairOk3 = io.chiTXDATTask.ready && (!fwdSnoopOpcode || io.chiDCTTask.ready)
  val pairOk4 = io.chiTXDATTask.ready && (!s4.datFwd || io.chiDCTTask.ready)
  val pairOk5 = io.chiTXDATTask.ready && (!s5.datFwd || io.chiDCTTask.ready)
  io.chiTXDATTask.valid := (downDatFrom5 && pairOk5) || (downDatFrom4 && pairOk4) ||
    (downDatFrom3 && pairOk3)
  io.chiDCTTask.valid := (downDatFrom5 && s5.datFwd && pairOk5) ||
    (downDatFrom4 && s4.datFwd && pairOk4) || (downDatFrom3 && fwdSnoopOpcode && pairOk3)
  val downDatSel = Mux(downDatFrom5, s5.task, Mux(downDatFrom4, s4.task, s3TxTask))
  io.chiTXDATTask.bits.task := downDatSel
  io.chiTXDATTask.bits.task.corrupt := downDatSel.corrupt || io.dsError_s5
  val downDatData = Mux(downDatFrom5, Mux(s5.datFromDS, io.dsRdata_s5, s5.data),
    Mux(downDatFrom4, s4.data, s3CapData))
  io.chiTXDATTask.bits.data := downDatData
  io.chiDCTTask.bits.task := downDatSel
  io.chiDCTTask.bits.task.chiOpcode := DownstreamDataOpcode.CompData
  io.chiDCTTask.bits.task.tgtID := downDatSel.fwdNID
  io.chiDCTTask.bits.task.txnID := downDatSel.fwdTxnID
  io.chiDCTTask.bits.task.homeNID := downDatSel.srcID
  io.chiDCTTask.bits.task.dbID := downDatSel.txnID
  io.chiDCTTask.bits.task.corrupt := downDatSel.corrupt || io.dsError_s5
  io.chiDCTTask.bits.data := downDatData
  val downDatFire3 = downDatFrom3 && pairOk3
  val downDatFire4 = downDatFrom4 && pairOk4
  val downDatFire5 = downDatFrom5 && pairOk5

  val downDatFire = downDatFire3 || downDatFire4 || downDatFire5
  io.victimReleaseDone.valid := downDatFire && downDatSel.releaseVictim
  io.victimReleaseDone.bits := downDatSel.mshrId

  // ---------------- s3 side effects ----------------
  val snoopInvalidates = snoopInvalidatesNow
  val dsReq_q = RegInit(0.U.asTypeOf(new DSRequest(p)))
  val dsWdata_q = RegInit(0.U.asTypeOf(new DSBlock(p)))
  val localRead = active && !needsMshr && !task.mshrTask &&
    (InternalOpcode.isRead(task.opcode) || snoopNeedsData)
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
    // CleanShared keeps the line in a shareable state after the dirty data
    // was written back; CleanInvalid and MakeInvalid remove it.
    io.metaWReq.bits.meta.state := Mux(task.opcode === InternalOpcode.CleanShared,
      CacheState.SC, CacheState.I)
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

  io.writeBackDrainDone.valid := isDrain
  io.writeBackDrainDone.bits := task.writeBackId
  io.cmoLineDone := flushInvalid || (cmoComplete &&
    (task.cmoAll || upRspFire3 || upRspFire4 || upRspFire5))

  // ---------------- stage advance ----------------
  val s3PendUpRsp = active && s3UpRspWant && !upRspFire3
  val s3PendUpDat = (active && s3UpDatWant && !upDatFire3) || s3DeferUpDat
  val s3PendDownRsp = active && s3DownRspWant && !downRspFire3
  val s3PendDownDat = (active && s3DownDatWant && !downDatFire3) || s3DeferDownDat
  val s3PendAny = s3PendUpRsp || s3PendUpDat || s3PendDownRsp || s3PendDownDat
  val s3VictimCapture = dirtyVictimCapture || dirtyCmoCapture

  // A completed MSHR task that loses the mshrDone port advances as an empty
  // shell and pulses one stage later.
  val s4AllFired = (!s4.pendUpRsp || upRspFire4) && (!s4.pendUpDat || upDatFire4) &&
    (!s4.pendDownRsp || downRspFire4) && (!s4.pendDownDat || downDatFire4) &&
    !s4.victimCapture
  val s5AllFired = (!s5.pendUpRsp || upRspFire5) && (!s5.pendUpDat || upDatFire5) &&
    (!s5.pendDownRsp || downRspFire5) && (!s5.pendDownDat || downDatFire5) &&
    !s5.victimCapture
  val s4DoneClaim = s4_valid && s4.doneEn && s4AllFired
  val s5DoneClaim = s5_valid && s5.doneEn && s5AllFired
  val s3DoneClaim = active && s3DoneEn && !s3PendAny && !s3VictimCapture && !flushInvalid
  val s3Pulse = s3DoneClaim && !s4DoneClaim && !s5DoneClaim
  io.mshrDone.valid := s3Pulse || s4DoneClaim || s5DoneClaim
  io.mshrDone.bits := Mux(s5DoneClaim, s5.task.mshrId,
    Mux(s4DoneClaim, s4.task.mshrId, task.mshrId))

  val s3Advance = active && (s3PendAny || s3VictimCapture ||
    (s3DoneClaim && !(s4DoneClaim || s5DoneClaim)))
  s4_valid := s3Advance
  when (s3Advance) {
    s4.task := s3TxTask
    s4.data := s3CapData
    s4.pendUpRsp := s3PendUpRsp
    s4.pendUpDat := s3PendUpDat
    s4.pendDownRsp := s3PendDownRsp
    s4.pendDownDat := s3PendDownDat
    s4.datFwd := (snoopWbbData || s3DeferDownDat) && fwdSnoopOpcode
    s4.datFromDS := s3DeferUpDat || s3DeferDownDat
    s4.victimCapture := s3VictimCapture
    s4.doneEn := s3DoneEn && !s3Pulse
  }
  s5_valid := s4_valid
  when (s4_valid) {
    s5.task := s4.task
    s5.data := s4.data
    s5.pendUpRsp := s4.pendUpRsp && !upRspFire4
    s5.pendUpDat := s4.pendUpDat && !upDatFire4
    s5.pendDownRsp := s4.pendDownRsp && !downRspFire4
    s5.pendDownDat := s4.pendDownDat && !downDatFire4
    s5.datFwd := s4.datFwd
    s5.datFromDS := s4.datFromDS
    s5.victimCapture := s4.victimCapture
    s5.doneEn := s4.doneEn && !s4DoneClaim
  }

  io.victimWrite.valid := s5_valid && s5.victimCapture
  io.victimWrite.bits.id := s5.task.mshrId
  io.victimWrite.bits.beatMask := Fill(p.beatCount, 1.U(1.W))
  io.victimWrite.bits.data := io.dsRdata_s5
  io.victimDataReady.valid := s5_valid && s5.victimCapture
  io.victimDataReady.bits := s5.task.mshrId

  // ---------------- in-flight status for admission accounting ----------------
  io.statusVecToTX(0).valid := active
  io.statusVecToTX(0).bits.valid := active
  io.statusVecToTX(0).bits.channel := task.channel
  io.statusVecToTX(0).bits.mshrTask := task.mshrTask
  io.statusVecToTX(0).bits.txTarget := task.txTarget
  io.statusVecToTX(0).bits.writeBackFull := task.writeBackFull
  io.statusVecToTX(0).bits.pftResp := task.pftResp
  io.statusVecToTX(1).valid := s4_valid
  io.statusVecToTX(1).bits.valid := s4_valid
  io.statusVecToTX(1).bits.channel := s4.task.channel
  io.statusVecToTX(1).bits.mshrTask := s4.task.mshrTask
  io.statusVecToTX(1).bits.txTarget := pendingTarget(s4)
  io.statusVecToTX(1).bits.writeBackFull := s4.task.writeBackFull
  io.statusVecToTX(1).bits.pftResp := s4.task.pftResp
  io.statusVecToTX(2).valid := s5_valid
  io.statusVecToTX(2).bits.valid := s5_valid
  io.statusVecToTX(2).bits.channel := s5.task.channel
  io.statusVecToTX(2).bits.mshrTask := s5.task.mshrTask
  io.statusVecToTX(2).bits.txTarget := pendingTarget(s5)
  io.statusVecToTX(2).bits.writeBackFull := s5.task.writeBackFull
  io.statusVecToTX(2).bits.pftResp := s5.task.pftResp

  assert(!(s3UpRspWant && (s3UpDatWant || s3DownDatWant || s3DownRspWant ||
    s3DeferUpDat || s3DeferDownDat)), "s3 task claims more than one transmit class")
  assert(!(s3DownRspWant && (s3DownDatWant || s3DeferDownDat)),
    "s3 Snoop claims both a response and a data task")
  assert(!(isSnoop && DownstreamSnoopTable.retToSrcIllegal(task.chiOpcode) && task.retToSrc),
    "Snoop with illegal RetToSrc request")
  assert(!(io.replResp_s3.valid && !task.mshrTask),
    "replacement results are only valid for MSHR replay tasks")

  private def pendingTarget(s: MainPipeStage): UInt = {
    val t = Wire(Vec(TxTarget.width, Bool()))
    t.foreach(_ := false.B)
    t(TxTarget.CchiRsp) := s.pendUpRsp
    t(TxTarget.CchiDat) := s.pendUpDat
    t(TxTarget.ChiRsp) := s.pendDownRsp
    t(TxTarget.ChiDat) := s.pendDownDat
    t(TxTarget.Dct) := s.pendDownDat && s.datFwd
    t.asUInt
  }
}

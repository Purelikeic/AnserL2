package anserl2

import chisel3._
import chisel3.util._

/**
  * Directory storage and the fixed s1/s2/s3 read contract.
  *
  * The replacement state uses a compact RRIP policy: invalid ways win,
  * otherwise the eligible way with the largest RRPV is selected. Two leader
  * sets steer SRRIP versus bimodal insertion for follower sets.
  */
class Directory(p: CacheParams) extends Module {
  val io = IO(new Bundle {
    val read = Flipped(Decoupled(new DirRead(p)))
    val resp = Valid(new DirResult(p))
    val replResp = Valid(new ReplacerResult(p))
    val metaWReq = Flipped(Valid(new MetaWrite(p)))
    val tagWReq = Flipped(Valid(new TagWrite(p)))
    val msInfo = Input(Vec(p.mshrCount, Valid(new MSHRInfo(p))))
  })

  val tags = RegInit(VecInit(Seq.fill(p.sets)(
    VecInit(Seq.fill(p.ways)(0.U(p.tagBits.W)))
  )))
  val metas = RegInit(VecInit(Seq.fill(p.sets)(
    VecInit(Seq.fill(p.ways)(0.U.asTypeOf(new MetaEntry(p))))
  )))
  val rrpv = RegInit(VecInit(Seq.fill(p.sets)(
    VecInit(Seq.fill(p.ways)(2.U(2.W)))
  )))
  val origin = RegInit(VecInit(Seq.fill(p.sets)(VecInit(Seq.fill(p.ways)(false.B)))))
  val psel = RegInit(512.U(10.W))
  val replacerWen = Wire(Bool())

  val writeBusy = io.metaWReq.valid || io.tagWReq.valid || replacerWen
  io.read.ready := !writeBusy

  when (io.metaWReq.valid) {
    metas(io.metaWReq.bits.set)(io.metaWReq.bits.way) := io.metaWReq.bits.meta
  }
  when (io.tagWReq.valid) {
    tags(io.tagWReq.bits.set)(io.tagWReq.bits.way) := io.tagWReq.bits.tag
  }

  val read_s2_valid = RegNext(io.read.fire, false.B)
  val read_s2 = RegEnable(io.read.bits, io.read.fire)
  val tags_s2 = Reg(Vec(p.ways, UInt(p.tagBits.W)))
  val metas_s2 = Reg(Vec(p.ways, new MetaEntry(p)))
  val rrpv_s2 = RegEnable(rrpv(io.read.bits.set), io.read.fire)
  val origin_s2 = RegEnable(origin(io.read.bits.set), io.read.fire)
  val request_s3 = RegEnable(read_s2, read_s2_valid)

  when (io.read.fire) {
    for (way <- 0 until p.ways) {
      tags_s2(way) := tags(io.read.bits.set)(way)
      metas_s2(way) := metas(io.read.bits.set)(way)
    }
  }

  val resultValid = RegNext(read_s2_valid, false.B)
  val occupied = Wire(Vec(p.ways, Bool()))
  for (way <- 0 until p.ways) {
    occupied(way) := io.msInfo.map { info =>
      info.valid &&
        info.bits.set === read_s2.set &&
        info.bits.way === way.U &&
        (info.bits.blockRefill || info.bits.dirHit) &&
        !info.bits.willFree
    }.reduce(_ || _)
  }

  val allowedMask = read_s2.wayMask & ~occupied.asUInt
  val invalidMask = VecInit((0 until p.ways).map { way =>
    !occupied(way) && read_s2.wayMask(way) && metas_s2(way).state === CacheState.I
  }).asUInt
  val hitMask = VecInit((0 until p.ways).map { way =>
    read_s2.tag === tags_s2(way) && metas_s2(way).state =/= CacheState.I
  }).asUInt

  val hasHit = Mux(read_s2.cmoAll, !occupied(read_s2.cmoWay) &&
    metas_s2(read_s2.cmoWay).state =/= CacheState.I, hitMask.orR)
  val hitWay = Mux(read_s2.cmoAll, read_s2.cmoWay, PriorityEncoder(hitMask))
  val hasFree = allowedMask.orR
  val invalidAllowed = invalidMask & allowedMask
  val eligibleRrpv = VecInit((0 until p.ways).map { way =>
    Mux(allowedMask(way), rrpv_s2(way), 0.U)
  })
  val maxRrpv = eligibleRrpv.reduce((a, b) => Mux(a >= b, a, b))
  val maxRrpvMask = VecInit((0 until p.ways).map { way =>
    allowedMask(way) && rrpv_s2(way) === maxRrpv
  }).asUInt
  val rripCandidate = PriorityEncoder(maxRrpvMask)
  val candidate = Mux(invalidAllowed.orR, PriorityEncoder(invalidAllowed),
    Mux(hasFree, rripCandidate, 0.U))
  val ownerHasWay = read_s2.refill && io.msInfo(read_s2.mshrId).valid &&
    io.msInfo(read_s2.mshrId).bits.wReplResp
  val ownerInfo = io.msInfo(read_s2.mshrId).bits
  val selectedWay = Mux(ownerHasWay, ownerInfo.way, Mux(hasHit, hitWay, candidate))
  val retry = !ownerHasWay && !hasHit && !hasFree && !read_s2.cmoAll
  val selectedMeta = Mux(ownerHasWay, ownerInfo.meta, metas_s2(selectedWay))
  val selectedTag = Mux(ownerHasWay, ownerInfo.metaTag, tags_s2(selectedWay))
  // ECC is explicitly deferred for the current implementation scope.
  val tagError = false.B

  val response = Wire(new DirResult(p))
  response.hit := hasHit
  response.way := selectedWay
  response.tag := Mux(hasHit, tags_s2(selectedWay), read_s2.tag)
  response.set := read_s2.set
  response.meta := selectedMeta
  response.error := tagError
  response.refill := read_s2.refill
  val response_s3 = RegEnable(response, 0.U.asTypeOf(new DirResult(p)), read_s2_valid)
  io.resp.valid := resultValid && !response_s3.refill
  io.resp.bits := response_s3
  io.resp.bits.error := io.resp.valid && response_s3.error

  val replacement = Wire(new ReplacerResult(p))
  replacement.way := selectedWay
  replacement.tag := selectedTag
  replacement.set := read_s2.set
  replacement.meta := selectedMeta
  replacement.mshrId := read_s2.mshrId
  replacement.retry := retry
  replacement.error := tagError
  val replacement_s3 = RegEnable(replacement, 0.U.asTypeOf(new ReplacerResult(p)), read_s2_valid)
  val refill_s3 = RegEnable(read_s2.refill, false.B, read_s2_valid)
  io.replResp.valid := resultValid && refill_s3
  io.replResp.bits := replacement_s3
  io.replResp.bits.error := io.replResp.valid && replacement_s3.error

  val rrpv_s3 = RegEnable(rrpv_s2, read_s2_valid)
  val origin_s3 = RegEnable(origin_s2, read_s2_valid)
  val freshReplacement_s3 = RegEnable(!ownerHasWay, read_s2_valid)
  val chosenMeta = response_s3.meta
  val chosenWay = response_s3.way
  val acquiringHit = request_s3.channel === TaskChannel.Req &&
    (InternalOpcode.needsCompAck(request_s3.opcode) || InternalOpcode.isStash(request_s3.opcode))
  val releaseHit = request_s3.channel === TaskChannel.Evt
  val updateHit = resultValid && response_s3.hit && (acquiringHit || releaseHit) && !request_s3.refill
  val updateRefill = resultValid && request_s3.refill && freshReplacement_s3 && !replacement_s3.retry
  replacerWen := updateHit || updateRefill
  val isPrefetch = request_s3.refill && request_s3.refillPrefetch ||
    !request_s3.refill && acquiringHit && InternalOpcode.isStash(request_s3.opcode) ||
    releaseHit && chosenMeta.prefetch
  val reqType = Cat(origin_s3(chosenWay), releaseHit, isPrefetch, request_s3.refill)
  val (leaderSrrip, leaderBrrip) = DRRIP.leaders(request_s3.set, p.setBits)
  val useBrrip = !leaderSrrip && (leaderBrrip || psel(9))
  val nextRrpv = DRRIP.next(rrpv_s3, chosenWay, response_s3.hit,
    chosenMeta.state === CacheState.I, useBrrip, reqType)
  when (replacerWen) {
    rrpv(request_s3.set) := nextRrpv
    origin(request_s3.set)(chosenWay) := response_s3.hit
  }
  when (resultValid && request_s3.refill && freshReplacement_s3 && !response_s3.hit) {
    when (leaderSrrip && psel =/= 1023.U) { psel := psel + 1.U }
      .elsewhen (leaderBrrip && psel =/= 0.U) { psel := psel - 1.U }
  }
}

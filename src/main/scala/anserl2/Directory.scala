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
    VecInit(Seq.fill(p.ways)(3.U(2.W)))
  )))
  val psel = RegInit(512.U(10.W))
  val brripCounter = RegInit(0.U(5.W))

  val writeBusy = io.metaWReq.valid || io.tagWReq.valid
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
    Mux(allowedMask(way), rrpv(read_s2.set)(way), 0.U)
  })
  val maxRrpv = eligibleRrpv.reduce((a, b) => Mux(a >= b, a, b))
  val maxRrpvMask = VecInit((0 until p.ways).map { way =>
    allowedMask(way) && rrpv(read_s2.set)(way) === maxRrpv
  }).asUInt
  val rripCandidate = PriorityEncoder(maxRrpvMask)
  val candidate = Mux(invalidAllowed.orR, PriorityEncoder(invalidAllowed),
    Mux(hasFree, rripCandidate, 0.U))
  val selectedWay = Mux(hasHit, hitWay, candidate)
  val retry = !hasHit && !hasFree && !read_s2.cmoAll
  val selectedMeta = metas_s2(selectedWay)
  val selectedTag = tags_s2(selectedWay)

  io.resp.valid := resultValid && !read_s2.refill
  io.resp.bits.hit := hasHit
  io.resp.bits.way := selectedWay
  io.resp.bits.tag := Mux(hasHit, tags_s2(selectedWay), read_s2.tag)
  io.resp.bits.set := read_s2.set
  io.resp.bits.meta := selectedMeta
  io.resp.bits.error := false.B
  io.resp.bits.refill := read_s2.refill

  io.replResp.valid := resultValid && read_s2.refill
  io.replResp.bits.way := selectedWay
  io.replResp.bits.tag := selectedTag
  io.replResp.bits.set := read_s2.set
  io.replResp.bits.meta := selectedMeta
  io.replResp.bits.mshrId := read_s2.mshrId
  io.replResp.bits.retry := retry
  io.replResp.bits.error := false.B

  when (resultValid && hasHit) {
    rrpv(read_s2.set)(selectedWay) := 0.U
  }.elsewhen (resultValid && read_s2.refill && !retry) {
    val leaderSrrip = read_s2.set === 0.U
    val leaderBrrip = read_s2.set === 1.U
    val useBrrip = leaderBrrip || (!leaderSrrip && psel(9))
    val insertion = Mux(useBrrip && brripCounter =/= 0.U, 3.U, 2.U)
    rrpv(read_s2.set)(selectedWay) := insertion
    brripCounter := brripCounter + 1.U
    when (leaderSrrip && psel =/= 1023.U) {
      psel := psel + 1.U
    }.elsewhen (leaderBrrip && psel =/= 0.U) {
      psel := psel - 1.U
    }
  }
}

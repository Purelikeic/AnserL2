package anserl2

import chisel3._
import chisel3.util._

/** Small best-offset prefetch generator trained by accepted cacheable requests. */
class BestOffsetPrefetch(p: CacheParams) extends Module {
  private val offsets = Seq(1, 2, 4, 8)
  val io = IO(new Bundle {
    val train = Input(Valid(UInt(p.addrBits.W)))
    val out = Decoupled(new PrefetchReq(p))
  })

  val lastValid = RegInit(false.B)
  val lastLine = RegInit(0.U((p.addrBits - p.lineOffsetBits).W))
  val scores = RegInit(VecInit(Seq.fill(offsets.size)(0.U(4.W))))
  val pending = RegInit(false.B)
  val pendingAddress = RegInit(0.U(ProtocolWidths.vaddr.W))

  val bestScore = scores.reduce((a, b) => Mux(a >= b, a, b))
  val bestMask = VecInit(scores.map(_ === bestScore)).asUInt
  val bestIndex = PriorityEncoder(bestMask)
  val offsetVec = VecInit(offsets.map(_.U(4.W)))
  val bestOffset = offsetVec(bestIndex)

  when (io.train.valid) {
    val line = io.train.bits(p.addrBits - 1, p.lineOffsetBits)
    when (lastValid) {
      val delta = line - lastLine
      for ((offset, i) <- offsets.zipWithIndex) {
        when (delta === offset.U && scores(i) =/= 15.U) {
          scores(i) := scores(i) + 1.U
        }.elsewhen (scores(i) =/= 0.U) {
          scores(i) := scores(i) - 1.U
        }
      }
    }
    lastValid := true.B
    lastLine := line
    when (!pending || io.out.ready) {
      pending := true.B
      pendingAddress := (line + bestOffset) << p.lineOffsetBits
    }
  }

  io.out.valid := pending
  io.out.bits.address := pendingAddress
  io.out.bits.unique := false.B
  io.out.bits.source := 0.U
  when (io.out.fire && !io.train.valid) {
    pending := false.B
  }
}

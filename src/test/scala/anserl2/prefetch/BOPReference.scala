package anserl2.prefetch

import scala.collection.mutable

/** Independent host-integer teacher model. Handshake cycle/address is the
  * common architectural input, not a DUT table/pointer/winner observation. */
private[prefetch] class BOPReference(addrBits: Int, cfg: BOPParameters) {
  private val entries = cfg.effectiveEntries(addrBits)
  private val idxBits = Integer.numberOfTrailingZeros(entries)
  private val tagBits = cfg.effectiveTagBits(addrBits)
  private val recent = mutable.Map.empty[Int, BigInt]
  private val delayed = mutable.Queue.empty[(BigInt, Int)]
  private val replies = mutable.Queue.empty[(Int, Int, Boolean)]
  private val scores = Array.fill(cfg.offsetList.size)(0)
  private val mask = (BigInt(1) << addrBits) - 1
  private var cycle = 0
  private var learning = false
  private var pointer = 0
  private var round = 0
  private var bestOffset = 2
  private var bestScore = 0
  var offset = 2
  var disabled = false
  var phases = 0
  private var confidencePenalty = 0
  def confidenceAllowsIssue: Boolean = !cfg.issueConfidenceGate || confidencePenalty < cfg.issueConfidenceThreshold
  def ready: Boolean = learning
  private def mapping(address: BigInt): (Int, BigInt) = {
    val line = (address & mask) >> 6
    val low = line & (entries - 1)
    val high = (line >> idxBits) & (entries - 1)
    ((low ^ high).toInt, (line >> idxBits) & ((BigInt(1) << tagBits) - 1))
  }
  def step(accepted: Option[BigInt], controlLatency: Int = 0): Unit = {
    val reply = replies.headOption.filter(_._1 == cycle)
    val oldLearning = learning
    accepted.foreach(_ => require(oldLearning, "teacher accepted training during idle"))
    val query = accepted.map { address =>
      val (index, tag) = mapping(address - cfg.offsetList(pointer) * 64)
      (pointer, recent.get(index).contains(tag))
    }
    val full = delayed.size == cfg.dQEntries
    if (query.isEmpty && delayed.headOption.exists(_._2 <= cycle)) {
      val (address, _) = delayed.dequeue()
      val (index, tag) = mapping(address)
      recent(index) = tag
    }
    accepted.filter(_ => !full).foreach { address =>
      val latency = if (controlLatency == 0) cfg.dQLatency else controlLatency
      delayed.enqueue((address, cycle + latency + 1))
    }
    query.foreach { case (index, hit) => replies.enqueue((cycle + 2, index, hit)) }
    reply.foreach(_ => replies.dequeue())
    if (!oldLearning) {
      java.util.Arrays.fill(scores, 0)
      pointer = 0
      round = 0
      offset = bestOffset
      disabled = bestScore < cfg.badScore
      if (phases > 0) {
        confidencePenalty = if (disabled) math.min(15, confidencePenalty + 2) else math.max(0, confidencePenalty - 1)
      }
      bestScore = 0
      learning = true
    } else {
      val finishRound = round >= cfg.roundMax
      accepted.foreach { _ =>
        if (pointer == cfg.offsetList.size - 1) { pointer = 0; round += 1 }
        else pointer += 1
      }
      var finishScore = false
      reply.filter(_._3).foreach { case (_, index, _) =>
        scores(index) = math.min(cfg.scoreMax, scores(index) + 1)
        if (scores(index) > bestScore) {
          bestScore = scores(index)
          bestOffset = cfg.offsetList(index)
        }
        finishScore = scores(index) >= cfg.scoreMax
      }
      if (finishRound || finishScore) { learning = false; phases += 1 }
    }
    cycle += 1
  }
}

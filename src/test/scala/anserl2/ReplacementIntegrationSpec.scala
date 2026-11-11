package anserl2

import anserl2.compactchi._

import chisel3._
import chiseltest._
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable.ArrayBuffer

/** Independent port-level vectors for the integrated Directory/MSHR/MainPipe/
  * DataStorage/WriteBackBuffer/E.b serializers. No reference RTL or DUT state
  * supplies expected addresses/data. Source: CPL2 Directory + tl2chi/MSHR;
  * Compact guide 8.3/8.4/8.6 and 10.3/10.4/10.6. */
class ReplacementIntegrationSpec extends AnyFlatSpec with IndexedTreadleTester with Matchers {
  private val p = CacheParams(capacityBytes = 1024, ways = 2, mshrCount = 2, wbbReserved = 2)
  private case class Req(op: BigInt, addr: BigInt, txn: BigInt)
  private case class Dat(txn: BigInt, id: Int, data: BigInt, resp: BigInt)
  private case class Ack(txn: BigInt, target: BigInt)

  private class Ports(dut: L2Slice) {
    val requests = ArrayBuffer.empty[Req]
    val copyback = ArrayBuffer.empty[Dat]
    val acks = ArrayBuffer.empty[Ack]
    val upstream = ArrayBuffer.empty[Dat]
    val cmoReplies = ArrayBuffer.empty[BigInt]
    val dirObservations = ArrayBuffer.empty[(BigInt, Boolean, BigInt)]

    dut.io.req.valid.poke(false.B)
    dut.io.evt.valid.poke(false.B)
    dut.io.prefetchTask.valid.poke(false.B)
    dut.io.upRspIn.valid.poke(false.B)
    dut.io.upDatIn.valid.poke(false.B)
    dut.io.downRsp.valid.poke(false.B)
    dut.io.downDat.valid.poke(false.B)
    dut.io.downSnp.valid.poke(false.B)
    dut.io.upRsp.ready.poke(true.B)
    dut.io.upDat.ready.poke(true.B)
    dut.io.upSnp.ready.poke(true.B)
    dut.io.downReq.ready.poke(true.B)
    dut.io.downTxRsp.ready.poke(true.B)
    dut.io.downTxDat.ready.poke(true.B)
    dut.io.sliceId.poke(0.U)
    dut.io.l2NodeId.poke(1.U)
    dut.io.homeNodeId.poke(8.U)
    dut.io.flush.poke(false.B)
    dut.io.vaddr.poke(0.U)

    def tick(): Unit = {
      if (dut.io.downReq.valid.peek().litToBoolean && dut.io.downReq.ready.peek().litToBoolean)
        requests += Req(dut.io.downReq.bits.opcode.peek().litValue,
          dut.io.downReq.bits.addr.peek().litValue, dut.io.downReq.bits.txnID.peek().litValue)
      if (dut.io.downTxDat.valid.peek().litToBoolean && dut.io.downTxDat.ready.peek().litToBoolean) {
        dut.io.downTxDat.bits.opcode.expect(DownstreamDataOpcode.CopyBackWrData)
        dut.io.downTxDat.bits.tgtID.expect(8.U)
        dut.io.downTxDat.bits.byteEnable.expect(((BigInt(1) << 32) - 1).U)
        dut.io.downTxDat.bits.respErr.expect(0.U)
        dut.io.downTxDat.bits.traceTag.expect(true.B)
        copyback += Dat(dut.io.downTxDat.bits.txnID.peek().litValue,
          dut.io.downTxDat.bits.dataID.peek().litValue.toInt,
          dut.io.downTxDat.bits.data.peek().litValue, dut.io.downTxDat.bits.resp.peek().litValue)
      }
      if (dut.io.downTxRsp.valid.peek().litToBoolean && dut.io.downTxRsp.ready.peek().litToBoolean) {
        dut.io.downTxRsp.bits.opcode.expect(DownstreamResponseOpcode.CompAck)
        acks += Ack(dut.io.downTxRsp.bits.txnID.peek().litValue,
          dut.io.downTxRsp.bits.tgtID.peek().litValue)
      }
      if (dut.io.upDat.valid.peek().litToBoolean && dut.io.upDat.ready.peek().litToBoolean)
        upstream += Dat(dut.io.upDat.bits.txnID.peek().litValue,
          dut.io.upDat.bits.dataID.peek().litValue.toInt,
          dut.io.upDat.bits.data.peek().litValue, dut.io.upDat.bits.resp.peek().litValue)
      if (dut.io.upRsp.valid.peek().litToBoolean && dut.io.upRsp.ready.peek().litToBoolean) {
        dut.io.upRsp.bits.opcode.expect(CompactChiOpcode.Rsp.CompCMO)
        cmoReplies += dut.io.upRsp.bits.txnID.peek().litValue
      }
      if (dut.io.dirResp_s3.valid.peek().litToBoolean)
        dirObservations += ((dut.io.dirResp_s3.bits.tag.peek().litValue,
          dut.io.dirResp_s3.bits.hit.peek().litToBoolean,
          dut.io.dirResp_s3.bits.meta.state.peek().litValue))
      dut.io.upSnp.valid.expect(false.B) // ReadOnce leaves no persistent upstream owner.
      dut.clock.step()
    }

    def until(condition: => Boolean): Unit = {
      var cycles = 0
      while (!condition && cycles < 100) { tick(); cycles += 1 }
      assert(condition, "replacement integration exceeded its bounded progress window")
    }

    def idle(): Unit = {
      until(!dut.io.msInfo.map(_.valid.peek().litToBoolean).contains(true))
      for (_ <- 0 until 3) tick()
      dut.io.msInfo.foreach(_.valid.expect(false.B))
    }

    def issue(address: BigInt, txn: Int, opcode: UInt = CompactChiOpcode.Req.ReadOnce): Unit = {
      dut.io.req.bits.addr.poke(address.U)
      dut.io.req.bits.opcode.poke(opcode)
      dut.io.req.bits.txnID.poke(txn.U)
      dut.io.req.bits.srcID.poke(2.U)
      dut.io.req.bits.tgtID.poke(1.U)
      dut.io.req.bits.size.poke(6.U)
      dut.io.req.bits.excl.poke(false.B)
      dut.io.req.bits.wayValid.poke(false.B)
      dut.io.req.bits.expCompData.poke((opcode == CompactChiOpcode.Req.ReadOnce).B)
      dut.io.req.valid.poke(true.B)
      until(dut.io.req.ready.peek().litToBoolean)
      tick()
      dut.io.req.valid.poke(false.B)
    }

    def acquire(address: BigInt, txn: Int, words: Seq[BigInt], dirty: Boolean,
                replacing: Boolean = false): BigInt = {
      val previous = requests.size
      issue(address, txn)
      until(requests.size > previous)
      val read = requests.last
      read.op shouldBe DownstreamOpcode.ReadNotSharedDirty.litValue
      read.addr shouldBe address
      if (replacing) dut.io.downReq.ready.poke(false.B)
      for (beat <- 0 until 2) {
        dut.io.downDat.valid.poke(true.B)
        dut.io.downDat.bits.opcode.poke(DownstreamDataOpcode.CompData)
        dut.io.downDat.bits.txnID.poke(read.txn.U)
        dut.io.downDat.bits.homeNID.poke(8.U)
        dut.io.downDat.bits.dbID.poke((40 + txn).U)
        dut.io.downDat.bits.resp.poke((if (dirty) 6 else 1).U)
        dut.io.downDat.bits.respErr.poke(0.U)
        dut.io.downDat.bits.traceTag.poke(false.B)
        dut.io.downDat.bits.dataID.poke((beat * 2).U)
        dut.io.downDat.bits.data.poke(words(beat).U)
        dut.io.downDat.bits.dataCheck.poke(ChiTestIntegrity.oddParity(words(beat)).U)
        dut.io.downDat.bits.poison.poke(0.U)
        until(dut.io.downDat.ready.peek().litToBoolean)
        tick()
      }
      dut.io.downDat.valid.poke(false.B)
      until(acks.exists(_ == Ack(40 + txn, 8)))
      read.txn
    }

    def readDone(txn: Int, words: Seq[BigInt]): Unit = {
      until(upstream.count(_.txn == txn) == 2)
      val beats = upstream.filter(_.txn == txn)
      beats.map(_.id).toSeq shouldBe Seq(0, 1)
      beats.map(_.data).toSeq shouldBe words
      idle()
    }

    def response(txn: BigInt, dbid: Int, opcode: UInt,
                 respErr: UInt = chi.RespErrEncodings.OK): Unit = {
      dut.io.downRsp.valid.poke(true.B)
      dut.io.downRsp.bits.opcode.poke(opcode)
      dut.io.downRsp.bits.txnID.poke(txn.U)
      dut.io.downRsp.bits.srcID.poke(8.U)
      dut.io.downRsp.bits.dbID.poke(dbid.U)
      dut.io.downRsp.bits.respErr.poke(respErr)
      dut.io.downRsp.bits.traceTag.poke(true.B)
      until(dut.io.downRsp.ready.peek().litToBoolean)
      tick()
      dut.io.downRsp.valid.poke(false.B)
    }

    def release(address: BigInt, txn: BigInt, opcode: UInt, dbid: Int,
                words: Seq[BigInt], resp: Int, compOnly: Boolean, upstreamTxn: Int,
                respErr: UInt = chi.RespErrEncodings.OK): Unit = {
      dut.io.downReq.ready.poke(false.B)
      until(dut.io.downReq.valid.peek().litToBoolean)
      for (_ <- 0 until 3) {
        dut.io.downReq.bits.opcode.expect(opcode)
        dut.io.downReq.bits.addr.expect(address.U)
        dut.io.downReq.bits.txnID.expect(txn.U)
        dut.io.downReq.bits.expCompAck.expect((opcode == DownstreamOpcode.WriteEvictOrEvict).B)
        dut.io.downReq.bits.allowRetry.expect(true.B)
        upstream.count(_.txn == upstreamTxn) shouldBe 0
        tick()
      }
      dut.io.downReq.ready.poke(true.B)
      tick()
      dut.io.downTxDat.ready.poke(false.B)
      dut.io.downTxRsp.ready.poke(false.B)
      for (_ <- 0 until 3) {
        dut.io.downTxDat.valid.expect(false.B) // DBID has not been returned.
        upstream.count(_.txn == upstreamTxn) shouldBe 0
        tick()
      }
      val before = copyback.size
      response(txn, dbid, if (compOnly) DownstreamResponseOpcode.Comp else DownstreamResponseOpcode.CompDBIDResp,
        respErr)
      if (compOnly) {
        until(dut.io.downTxRsp.valid.peek().litToBoolean)
        for (_ <- 0 until 3) {
          dut.io.downTxRsp.bits.txnID.expect(dbid.U)
          dut.io.downTxRsp.bits.tgtID.expect(8.U)
          dut.io.downTxRsp.bits.traceTag.expect(true.B)
          dut.io.downTxDat.valid.expect(false.B)
          // The Slice response queue owns this immutable flit after enqueue;
          // MSHR retirement need not wait for the external wire handshake.
          tick()
        }
        dut.io.downTxRsp.ready.poke(true.B)
        until(acks.contains(Ack(dbid, 8)))
        acks.count(_ == Ack(dbid, 8)) shouldBe 1
        copyback.size shouldBe before
      } else {
        until(dut.io.downTxDat.valid.peek().litToBoolean)
        for (beat <- 0 until 2) {
          for (_ <- 0 until 3) {
            dut.io.downTxDat.valid.expect(true.B)
            dut.io.downTxDat.bits.txnID.expect(dbid.U)
            dut.io.downTxDat.bits.dataID.expect((beat * 2).U)
            dut.io.downTxDat.bits.data.expect(words(beat).U)
            dut.io.downTxDat.bits.resp.expect(resp.U)
            tick()
          }
          dut.io.downTxDat.ready.poke(true.B)
          tick()
          dut.io.downTxDat.ready.poke(false.B)
        }
        val sent = copyback.drop(before)
        sent.map(_.id).toSeq shouldBe Seq(0, 2)
        sent.map(_.data).toSeq shouldBe words
        sent.map(_.txn).toSeq shouldBe Seq(BigInt(dbid), BigInt(dbid))
        acks.contains(Ack(dbid, 8)) shouldBe false
        dut.io.downTxRsp.ready.poke(true.B)
      }
      dut.io.downTxDat.ready.poke(true.B)
    }

    def hit(address: BigInt, txn: Int, words: Seq[BigInt], state: Int): Unit = {
      val before = requests.size
      val observation = dirObservations.size
      issue(address, txn)
      readDone(txn, words)
      requests.size shouldBe before
      dirObservations.drop(observation).exists(x => x == ((p.tagOf(address), true, BigInt(state)))) shouldBe true
    }
  }

  it should "replace real same-set lines through clean Comp clean DBID and dirty copyback paths" taggedAs(SlowTest) in {
    test(new L2Slice(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      val ports = new Ports(dut)
      val addresses = Seq(0x1000, 0x1200, 0x1400, 0x1600, 0x1800).map(BigInt(_))
      val words = addresses.indices.map(i => Seq(BigInt(0x1100 + i), (BigInt(1) << 240) + i + 1))
      // CPL2 demand refill inserts at zero. First two fills use invalid ways;
      // equal RRPVs then evict way 0, age way 1, then evict way 1, then way 0.
      ports.acquire(addresses(0), 1, words(0), dirty = false)
      ports.readDone(1, words(0))
      ports.acquire(addresses(1), 2, words(1), dirty = false)
      ports.readDone(2, words(1))
      val third = ports.acquire(addresses(2), 3, words(2), dirty = true, replacing = true)
      ports.release(addresses(0), third, DownstreamOpcode.WriteEvictOrEvict, 71,
        words(0), 1, compOnly = true, upstreamTxn = 3)
      ports.readDone(3, words(2))
      val fourth = ports.acquire(addresses(3), 4, words(3), dirty = false, replacing = true)
      ports.release(addresses(1), fourth, DownstreamOpcode.WriteEvictOrEvict, 72,
        words(1), 1, compOnly = false, upstreamTxn = 4)
      ports.readDone(4, words(3))
      val fifth = ports.acquire(addresses(4), 5, words(4), dirty = false, replacing = true)
      ports.release(addresses(2), fifth, DownstreamOpcode.WriteBackFull, 73,
        words(2), 6, compOnly = false, upstreamTxn = 5)
      ports.readDone(5, words(4))
      ports.hit(addresses(3), 6, words(3), state = 1)
      ports.hit(addresses(4), 7, words(4), state = 1)
      ports.requests.count(_.op == DownstreamOpcode.WriteEvictOrEvict.litValue) shouldBe 2
      ports.requests.count(_.op == DownstreamOpcode.WriteBackFull.litValue) shouldBe 1
    }
  }

  it should "invalidate a dirty victim after WriteBackFull NDERR and route its next read downstream" taggedAs(SlowTest) in {
    test(new L2Slice(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      val ports = new Ports(dut)
      val addresses = Seq(0x1000, 0x1200, 0x1400).map(BigInt(_))
      val words = addresses.indices.map(i => Seq(BigInt(0x2100 + i), (BigInt(1) << 240) + i + 1))

      // Fill both ways, then make the third demand replace dirty B.
      ports.acquire(addresses(0), 1, words(0), dirty = true)
      ports.readDone(1, words(0))
      ports.acquire(addresses(1), 2, words(1), dirty = false)
      ports.readDone(2, words(1))
      val aTxn = ports.acquire(addresses(2), 3, words(2), dirty = false, replacing = true)
      ports.release(addresses(0), aTxn, DownstreamOpcode.WriteBackFull, 71,
        words(0), 6, compOnly = false, upstreamTxn = 3, respErr = chi.RespErrEncodings.NDERR)

      // A is denied; its zero data response is separate from B's victim cleanup.
      ports.until(ports.upstream.count(_.txn == 3) == 2)
      ports.upstream.filter(_.txn == 3).map(_.data).toSeq shouldBe Seq(0, 0)
      ports.idle()

      // The stale B data remains in DataStorage, but its directory entry is I.
      // A new B read must therefore acquire fresh data through the lower level.
      val before = ports.requests.size
      ports.acquire(addresses(0), 4, words(0), dirty = false)
      ports.requests.size should be > before
      ports.readDone(4, words(0))
    }
  }

  it should "write dirty CleanShared data and retain the clean line before a later invalidate" in {
    test(new L2Slice(CompactChiParams(tagAliasBits = 1), ChiParams(), p)) { dut =>
      val ports = new Ports(dut)
      val address = BigInt(0x1000)
      val words = Seq(BigInt(0xabcdef), (BigInt(1) << 248) + 0x12345)
      ports.acquire(address, 1, words, dirty = true)
      ports.readDone(1, words)
      ports.hit(address, 2, words, state = 3)
      ports.issue(address, 3, CompactChiOpcode.Req.CleanShared)
      dut.io.downReq.ready.poke(false.B)
      ports.until(dut.io.downReq.valid.peek().litToBoolean)
      val owner = dut.io.downReq.bits.txnID.peek().litValue
      ports.release(address, owner, DownstreamOpcode.WriteCleanFull, 81,
        words, 6, compOnly = false, upstreamTxn = 3)
      ports.until(ports.requests.exists(_.op == DownstreamOpcode.CleanShared.litValue))
      ports.response(owner, 0, DownstreamResponseOpcode.Comp)
      ports.until(ports.cmoReplies.contains(BigInt(3)))
      ports.idle()
      ports.hit(address, 4, words, state = 2) // CleanShared retains clean Unique data.
      // A subsequent CleanInvalid uses Evict, without copyback or a victim CompAck.
      val before = ports.copyback.size
      ports.issue(address, 5, CompactChiOpcode.Req.CleanInvalid)
      ports.until(ports.requests.exists(_.op == DownstreamOpcode.Evict.litValue))
      val evict = ports.requests.last
      evict.addr shouldBe address
      ports.response(evict.txn, 82, DownstreamResponseOpcode.Comp)
      ports.until(ports.requests.exists(_.op == DownstreamOpcode.CleanInvalid.litValue))
      ports.response(evict.txn, 0, DownstreamResponseOpcode.Comp)
      ports.until(ports.cmoReplies.contains(BigInt(5)))
      ports.idle()
      ports.copyback.size shouldBe before
      ports.acks.contains(Ack(82, 8)) shouldBe false
      // Check invalidation by a real miss/refill, rather than by port quietness.
      ports.acquire(address, 6, words, dirty = false)
      ports.readDone(6, words)
    }
  }
}

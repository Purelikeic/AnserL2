package anserl2.compactchi

import chisel3._
import chisel3.util.{Decoupled, Fill, Mux1H, OHToUInt, PriorityEncoderOH}

/** One CopyBackWrData beat entering the writeback buffer. */
class TlCopyBackBufIn(c: CompactChiParams) extends Bundle {
  /** Wider than a legal Compact CHI DataID so a too-large value is not
    * truncated into the field; the DataID check refuses it instead.
    */
  val dataId = UInt((c.dataIdBits + 1).W)
  val data = UInt(c.dataBits.W)
}

/** One buffered CopyBackWrData beat offered upstream. */
class TlCopyBackBufOut(c: CompactChiParams) extends Bundle {
  val opcode = UInt(c.upDatOpcodeBits.W)
  /** Home's data buffer ID of this writeback; zero while out.valid is low. */
  val txnID = UInt(c.dbidBits.W)
  val dataId = UInt(c.dataIdBits.W)
  val data = UInt(c.dataBits.W)
  /** Full-line byte enable: all ones while out.valid is high and zero otherwise. */
  val byteEnable = UInt(c.byteEnableBits.W)
  /** NoError while out.valid is high and zero otherwise. The beats this buffer
    * stores cannot be corrupt or denied, so respErr has no input.
    */
  val respErr = UInt(c.respErrBits.W)
  /** UC_PD while out.valid is high and zero otherwise. The manual names a
    * pass-dirty beat CopyBackWrData_UD_PD but has no UD_PD Resp, so the beat
    * names UC_PD, the only pass-dirty encoding.
    */
  val resp = UInt(c.respBits.W)
}

/** Buffers the CopyBackWrData beats of one writeback until the upstream DAT
  * channel may send them.
  *
  * There is one slot per legal DataID. A beat enters the slot named by its
  * DataID on in.fire and becomes visible on out only after that clock edge,
  * with no bypass. The lowest occupied DataID is offered whenever maySendData
  * is true, and only the matching out handshake clears its slot, so dropping
  * maySendData holds every stored beat. An illegal DataID, or a beat for an
  * occupied slot, leaves in.ready low and stores nothing. clear drops every
  * stored beat; while it is high in.ready stays low, so no beat is stored.
  *
  * Only a whole ReleaseData line reaches this buffer, so partial writes are
  * not representable: the byte enable is not an input and an offered beat
  * enables every byte. Such a beat cannot be corrupt or denied, so respErr
  * is not an input and an offered beat reports NoError. The beat carries the
  * whole dirty line, so it names the pass-dirty Resp UC_PD, also not an input.
  *
  * The DBID is not stored per slot: every offered beat carries the dbid input,
  * which reaches out.bits.txnID only while out.valid is high.
  */
class TlCopyBackBuf(c: CompactChiParams) extends Module {
  val beats = 512 / c.dataBits

  val io = IO(new Bundle {
    val in = Flipped(Decoupled(new TlCopyBackBufIn(c)))
    val maySendData = Input(Bool())
    val clear = Input(Bool())
    /** DBID of the writeback the stored beats belong to. */
    val dbid = Input(UInt(c.dbidBits.W))
    val out = Decoupled(new TlCopyBackBufOut(c))
  })

  val valid = Seq.fill(beats)(RegInit(false.B))
  val data = Seq.fill(beats)(Reg(UInt(c.dataBits.W)))

  val occupied = VecInit(valid).asUInt.orR
  // One-hot selection also covers 512-bit data, whose single legal DataID is
  // zero bits wide.
  val offeredOneHot = PriorityEncoderOH(VecInit(valid).asUInt)
  val offeredId = OHToUInt(offeredOneHot)

  val idFits = (io.in.bits.dataId.pad(c.dataIdBits + 1) >> c.dataIdBits) === 0.U
  val idInRange = idFits && io.in.bits.dataId < beats.U
  // A one-hot match avoids indexing the slot Vec with an illegal DataID.
  val inMatch = (0 until beats).map(i => io.in.bits.dataId === i.U)
  val slotEmpty = Mux1H(inMatch.zip(valid.map(v => !v)))

  // ready depends neither on in.valid nor on maySendData, so an empty slot
  // still accepts a beat while stored beats are held.
  io.in.ready := !io.clear && idInRange && slotEmpty

  for (i <- 0 until beats) {
    when(io.clear) {
      valid(i) := false.B
    }.elsewhen(io.in.fire && io.in.bits.dataId === i.U) {
      data(i) := io.in.bits.data
      valid(i) := true.B
    }.elsewhen(io.out.fire && offeredOneHot(i)) {
      valid(i) := false.B
    }
  }

  // clear drops the beats, so this cycle must not hand one to the upstream.
  io.out.valid := !io.clear && io.maySendData && occupied
  io.out.bits.opcode := Mux(io.out.valid, CompactChiOpcode.Dat.CopyBackWrData, 0.U)
  io.out.bits.txnID := Mux(io.out.valid, io.dbid, 0.U)
  io.out.bits.dataId := Mux(io.out.valid, offeredId, 0.U)
  io.out.bits.data := Mux(io.out.valid, Mux1H(offeredOneHot.asBools.zip(data)), 0.U)
  io.out.bits.byteEnable := Mux(io.out.valid, Fill(c.byteEnableBits, 1.U), 0.U)
  io.out.bits.respErr := Mux(io.out.valid, CompactChiRespErr.NoError, 0.U)
  io.out.bits.resp := Mux(io.out.valid, TlCompactChiMap.Resp.UC_PD.U, 0.U)
}
